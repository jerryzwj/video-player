package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar

/**
 * 内置播放器（ExoPlayer）：m3u8 / mp4 都直接在这里播，不唤起浏览器。
 *
 * 控制条是自绘的，一屏搞定这些事：
 * 剧名 + 实时网速、进度条（可拖可点）、时间、上一集、快退 10s、播放暂停、快进 10s、下一集、选集。
 * 一集放完自动接下一集；选集直接把整部剧的地址列表带进来，换集就是换一个 mediaItem，不用重进页面。
 * 画面默认「完整显示」（FIT），竖屏短剧不再被裁；遥控器菜单键可切「铺满裁边」。
 */
class PlayerActivity : ThemedActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var pbLoad: ProgressBar
    private lateinit var tvLoad: TextView
    private lateinit var tvError: TextView
    private lateinit var layCtl: LinearLayout
    private lateinit var tvName: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvTime: TextView
    private lateinit var timeBar: DefaultTimeBar
    private lateinit var btnPrev: TextView
    private lateinit var btnPlay: TextView
    private lateinit var btnNext: TextView
    private lateinit var btnList: TextView
    private lateinit var btnSpeed: TextView

    /** 本机偏好：倍速 / 缓冲档位 */
    private lateinit var store: TvStore

    /** 用户选的常速倍速（长按 3 倍速只是临时加速，松手回到这个值） */
    private var userSpeed = 1f

    private var dramaTitle = ""
    private var api = ""
    private var ids = ""
    private var pic = ""

    /** 右上角投屏按钮（协议层在 Dlna，交互在 CastHelper） */
    private lateinit var btnCast: TextView
    private lateinit var cast: CastHelper

    /** 整部剧的集数：[0]=名称 [1]=地址 */
    private var eps: List<Pair<String, String>> = emptyList()
    private var curIdx = 0

    private var playRetries = 0
    private val playRetryMax = 5

    /** 进后台前是否在播放：回来后按这个状态续播，不让切后台把播放打断 */
    private var wasPlaying = false

    /** true=完整画面（FIT），false=铺满裁边（ZOOM） */
    private var fitMode = true
    private var buffering = false
    private var scrubbing = false
    private var flashUntil = 0L

    /** 待跳转的上次进度：READY 的时候一次性消费掉 */
    private var pendingSeek = 0L
    private var lastSaveAt = 0L
    private lateinit var shelf: Shelf
    private lateinit var tvHud: TextView

    /** 手势：长按 3 倍速、左右滑动快退快进 */
    private var touchX0 = 0f
    private var touchY0 = 0f
    private var touchBase = 0L
    private var dragging = false
    private var boosting = false
    private var seekPreview = 0L
    private var longPressRun: Runnable? = null
    private var hudRun: Runnable? = null

    private val ui = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            NetSpeed.sample()
            refreshCtl()
            refreshSpeed()
            // 投屏中顺手把电视那边的进度同步回来
            cast.poll()
            // 每 5 秒把播放位置落到历史里，退出 / 断电都能接着看
            val now = SystemClock.elapsedRealtime()
            if (now - lastSaveAt >= 5000L) {
                lastSaveAt = now
                saveProgress()
            }
            ui.postDelayed(this, 500)
        }
    }

    private val hideCtl = Runnable { if (!isFinishing && !isDestroyed) hideCtlNow() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyImmersive(force = true)
        setContentView(R.layout.activity_player)

        playerView = findViewById(R.id.player)
        pbLoad = findViewById(R.id.pbLoad)
        tvLoad = findViewById(R.id.tvLoad)
        tvError = findViewById(R.id.tvError)
        tvHud = findViewById(R.id.tvHud)
        layCtl = findViewById(R.id.layCtl)
        tvName = findViewById(R.id.tvName)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvTime = findViewById(R.id.tvTime)
        timeBar = findViewById(R.id.timeBar)
        btnPrev = findViewById(R.id.btnPrev)
        btnPlay = findViewById(R.id.btnPlay)
        btnNext = findViewById(R.id.btnNext)
        btnList = findViewById(R.id.btnList)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnCast = findViewById(R.id.btnCast)
        cast = CastHelper(this, btnCast) {
            val e = eps.getOrNull(curIdx)
            if (e == null) null else (e.second to (if (dramaTitle.isEmpty()) e.first else "$dramaTitle · ${e.first}"))
        }
        cast.onPauseLocal = { player?.pause() }
        cast.onResumeLocal = { at ->
            player?.seekTo(at)
            player?.play()
        }
        cast.onChange = { refreshCtl() }
        cast.onFlash = { flash(it) }
        btnCast.setOnClickListener { cast.click() }

        store = TvStore(this)
        userSpeed = store.playSpeed

        // 电视没有重力感应：固定横屏，完整画面看全；手机模式等视频尺寸回来再定方向
        if (!UiMode.isPhoneNow(this)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            // 触摸模式下 requestFocus 会被系统拒掉（外接鼠标 / 调试时点过屏就会进这个模式），
            // 遥控器要焦点就等于白要，所以电视上这些按钮都允许触摸模式拿焦点
            listOf(btnPlay, btnPrev, btnNext, btnList, btnSpeed, btnCast)
                .forEach { it.isFocusableInTouchMode = true }
        }

        // 用自己的控制条，关掉 media3 那套
        playerView.setUseController(false)
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT

        // 手势：长按 3 倍速、左右滑动快退快进、单击唤出控制条（触摸只在画面上，不抢控制条按钮）
        playerView.setOnTouchListener { _, ev -> onPlayTouch(ev) }

        // 进度条自己可以拿焦点：遥控器停在它上面时左右键就前后跳 10 秒
        timeBar.setKeyTimeIncrement(10_000L)
        if (!UiMode.isPhoneNow(this)) bindTvSeek(timeBar)
        timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                scrubbing = true
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                tvTime.text = fmt(position) + "/" + fmt(player?.duration ?: 0)
                scheduleHide()
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubbing = false
                if (!canceled) {
                    if (cast.isActive) cast.seek(position) else player?.seekTo(position)
                }
                scheduleHide()
            }
        })

        dramaTitle = intent.getStringExtra("name").orEmpty().ifEmpty {
            intent.getStringExtra("title").orEmpty()
        }
        api = intent.getStringExtra("api").orEmpty()
        ids = intent.getStringExtra("ids").orEmpty()
        pic = intent.getStringExtra("pic").orEmpty()

        eps = parseEps(intent)
        if (eps.isEmpty()) {
            val u = intent.getStringExtra("url").orEmpty()
            if (u.isEmpty()) {
                showError("没有播放地址")
                return
            }
            val n = intent.getStringExtra("ep").orEmpty().ifEmpty { dramaTitle }
            eps = listOf(n to u)
        }
        curIdx = intent.getIntExtra("epIdx", 0).coerceIn(0, eps.size - 1)

        val multi = eps.size > 1
        btnPrev.visibility = if (multi) View.VISIBLE else View.GONE
        btnNext.visibility = if (multi) View.VISIBLE else View.GONE
        btnList.visibility = if (multi) View.VISIBLE else View.GONE
        fitButtonsToScreen()

        btnPlay.setOnClickListener {
            if (cast.isActive) {
                // 投屏中：这颗按钮控制的是电视
                cast.toggle()
                scheduleHide()
                return@setOnClickListener
            }
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
            refreshCtl()
            scheduleHide()
        }
        btnPrev.setOnClickListener {
            if (curIdx > 0) playIndex(curIdx - 1) else flash("已经是第一集")
            scheduleHide()
        }
        btnNext.setOnClickListener {
            if (curIdx + 1 < eps.size) playIndex(curIdx + 1) else flash("已经是最后一集")
            scheduleHide()
        }
        btnList.setOnClickListener { showEpisodeList() }
        btnSpeed.setOnClickListener { showSpeed() }

        // 点画面：呼出 / 收起控制条
        playerView.setOnClickListener { toggleCtl() }

        shelf = Shelf(this)
        NetSpeed.reset()
        buildPlayer()
        playIndex(curIdx, first = true)
    }

    /** intent 里带的整剧列表：每项 "集名\u0001地址" */
    private fun parseEps(i: Intent): List<Pair<String, String>> {
        val raw = i.getStringArrayListExtra("eps") ?: return emptyList()
        return raw.mapNotNull { s ->
            val k = s.indexOf('\u0001')
            if (k <= 0 || k >= s.length - 1) null else s.substring(0, k) to s.substring(k + 1)
        }
    }

    /**
     * 按钮行按屏幕宽度两套排法：
     * 窄屏（手机竖屏）四个按钮均分剩下的宽度，一个都不会被挤出屏幕；
     * 宽屏（电视 / 横屏）保持内容宽度靠右排，按钮不会被拉成一长条。
     */
    /**
     * 布局是「时间一行、按钮一行」。
     * 窄屏（手机竖屏）四个按钮均分整行，每颗都够大，文字不会被截成省略号；
     * 宽屏（电视 / 横屏）保持内容宽度靠左排，不被拉成长条。
     */
    private fun fitButtonsToScreen() {
        val wide = resources.configuration.screenWidthDp >= 600
        val row2 = findViewById<LinearLayout>(R.id.layBtns2) ?: return
        val visibleCount = (0 until row2.childCount).count {
            (row2.getChildAt(it) as? TextView)?.visibility == View.VISIBLE
        }
        var first = true
        if (visibleCount == 1) {
            // 只剩播放/暂停一颗按钮：保持内容宽度、不独占整行，在该行水平垂直居中
            row2.gravity = android.view.Gravity.CENTER
        } else {
            row2.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        }
        for (i in 0 until row2.childCount) {
            val v = row2.getChildAt(i) as? TextView ?: continue
            val lp = v.layoutParams as LinearLayout.LayoutParams
            if (visibleCount == 1) {
                lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                lp.marginStart = 0
                v.gravity = android.view.Gravity.CENTER
            } else if (wide) {
                lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                lp.marginStart = if (first) 0 else dp(10)
            } else {
                lp.width = 0
                lp.weight = 1f
                lp.marginStart = if (first) 0 else dp(8)
            }
            first = false
            v.layoutParams = lp
            v.maxLines = 1
            v.ellipsize = android.text.TextUtils.TruncateAt.END
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildPlayer() {
        player?.release()
        // 统一走 Playback：缓冲档位在这生效，本地文件（content://）也能直接播
        val p = Playback.build(this, store.bufferMode)
        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {

            override fun onPlayerError(error: PlaybackException) {
                // 直链连不上多半是一时网络抖动：同一条地址重试几次，间隔逐步拉长。
                // 这里不自动换 DNS —— 换错一次反而会把本来能用的解析结果丢掉。
                if (playRetries < playRetryMax && Http.isRetryable(error.cause ?: error)) {
                    playRetries++
                    showError("连接中断，正在重试（$playRetries/$playRetryMax）…")
                    tvError.postDelayed({
                        if (!isFinishing) resumeCurrent()
                    }, 700L * playRetries)
                    return
                }
                showError(
                    "播放失败：${error.errorCodeName}\n${error.message ?: ""}\n\n" +
                        "1. 返回选集页重新点一集（直链有时效）\n" +
                        "2. 反复失败就在主页换个采集源再试"
                )
            }

            override fun onPlaybackStateChanged(state: Int) {
                syncKeepAwake()
                when (state) {
                    Player.STATE_BUFFERING -> setBuffering(true)
                    Player.STATE_READY -> {
                        tvError.visibility = View.GONE
                        setBuffering(false)
                        // 续播：从历史里记下的位置接上，只跳这一次
                        if (pendingSeek > 0) {
                            val at = pendingSeek
                            pendingSeek = 0
                            p.seekTo(at)
                            flash("接着看 " + fmt(at))
                        }
                    }
                    Player.STATE_ENDED -> {
                        setBuffering(false)
                        // 一集放完自动接下一集，最后一集就停在这
                        if (curIdx + 1 < eps.size) {
                            flash("下一集")
                            playIndex(curIdx + 1)
                        } else {
                            flash("已是最后一集")
                        }
                    }
                    else -> setBuffering(false)
                }
            }

            /**
             * 竖屏短剧：手机模式下把播放页跟着转成竖屏，画面铺满整块屏；
             * 电视没有重力感应，保持横屏用完整画面看全，不裁。
             */
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                if (!UiMode.isPhoneNow(this@PlayerActivity)) return
                val portrait = videoSize.height > videoSize.width
                val target = if (portrait) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
                if (requestedOrientation != target) {
                    requestedOrientation = target
                    window.decorView.post {
                        if (!isFinishing) applyImmersive(force = true)
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncKeepAwake()     // 播放中亮屏，别让手机到点自己息屏
                if (isPlaying) {
                    playRetries = 0     // 真的播起来了，重试额度重新算
                    hideCtlSoon()
                } else {
                    showCtl()           // 暂停就把控制条浮出来，顺便看剧名
                }
                refreshCtl()
            }
        })
    }

    /**
     * 播放中亮屏：只要这一集是在放（含缓冲），就一直亮着，不会到点被系统息屏。
     * 暂停或退出播放页就撤掉，交回系统管。
     */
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

    /**
     * 手指手势（只挂在画面上，控制条按钮照旧自己处理）：
     *  - 长按 0.5 秒不放 → 3 倍速播放，松手回 1 倍；
     *  - 左右滑动 → 快退 / 快进，整屏宽约等于 90 秒，松手才真的跳；
     *  - 轻点一下 → 控制条显隐。
     */
    private fun onPlayTouch(ev: MotionEvent): Boolean {
        // 投屏中手势只管电视：滑动换进度、轻点收放控制条，长按加速就不做了
        if (cast.isActive) return onCastTouch(ev)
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
                        showHud("3 倍速播放中 · 松手回到 " + Playback.speedLabel(userSpeed))
                    }
                }
                longPressRun = r
                ui.postDelayed(r, 500)
            }

            MotionEvent.ACTION_MOVE -> {
                if (p == null) return false
                val dx = ev.x - touchX0
                val dy = ev.y - touchY0
                // 横向为主、超过一点距离才算滑动，免得长按时手抖误判
                if (Math.abs(dx) > dp(20) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    longPressRun?.let { ui.removeCallbacks(it) }
                    longPressRun = null
                    if (boosting) {
                        boosting = false
                        p.setPlaybackSpeed(userSpeed)
                    }
                    dragging = true
                    val dur = if (p.duration > 0) p.duration else 0L
                    val w = playerView.width.takeIf { it > 0 } ?: 1
                    val shift = (dx / w) * SPAN_MS
                    val upTo = if (dur > 0) dur else Long.MAX_VALUE
                    seekPreview = (touchBase + shift.toLong()).coerceIn(0L, upTo)
                    val arrow = if (shift >= 0) "快进 " else "快退 "
                    showHud(arrow + fmt(Math.abs(shift.toLong())) + "  →  " + fmt(seekPreview), autoHide = false)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                longPressRun?.let { ui.removeCallbacks(it) }
                longPressRun = null
                if (p != null) {
                    if (boosting) {
                        boosting = false
                        p.setPlaybackSpeed(userSpeed)
                        showHud("已回到 " + Playback.speedLabel(userSpeed), autoHide = true)
                    } else if (dragging) {
                        p.seekTo(seekPreview)
                        showHud("已跳到 " + fmt(seekPreview), autoHide = true)
                        refreshCtl()
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        toggleCtl()
                    }
                }
                dragging = false
            }
        }
        return true
    }

    /** 投屏中的手势：左右滑 = 电视换进度，轻点 = 收放控制条 */
    private fun onCastTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX0 = ev.x
                touchY0 = ev.y
                touchBase = cast.positionMs
                dragging = false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - touchX0
                val dy = ev.y - touchY0
                if (Math.abs(dx) > dp(20) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    dragging = true
                    val w = playerView.width.takeIf { it > 0 } ?: 1
                    val shift = (dx / w) * SPAN_MS
                    val upTo = if (cast.durationMs > 0) cast.durationMs else Long.MAX_VALUE
                    seekPreview = (touchBase + shift.toLong()).coerceIn(0L, upTo)
                    val arrow = if (shift >= 0) "快进 " else "快退 "
                    showHud(arrow + fmt(Math.abs(shift.toLong())) + "  →  " + fmt(seekPreview), autoHide = false)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    cast.seek(seekPreview)
                    showHud("电视已跳到 " + fmt(seekPreview), autoHide = true)
                } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    toggleCtl()
                }
                dragging = false
            }
        }
        return true
    }

    /** 手势用的浮动提示，autoHide=false 时由后续手势覆盖或松手时收起 */
    private fun showHud(msg: String, autoHide: Boolean = true) {
        hudRun?.let { ui.removeCallbacks(it) }
        tvHud.text = msg
        tvHud.visibility = View.VISIBLE
        if (autoHide) {
            val r = Runnable { if (!isFinishing && !isDestroyed) tvHud.visibility = View.GONE }
            hudRun = r
            ui.postDelayed(r, 1400)
        }
    }

    /** 播当前索引这一集（换集也走这里） */
    private fun playIndex(i: Int, first: Boolean = false) {
        val e = eps.getOrNull(i) ?: return
        curIdx = i
        val title = if (dramaTitle.isEmpty()) e.first else "$dramaTitle · ${e.first}"
        tvName.text = title
        addHistory(e.second, e.first)

        // 投屏中换集：新地址推给电视播，本机画面和播放器都不动
        if (cast.switchTo(e.second, title)) {
            if (!first) showCtl()
            return
        }

        val meta = MediaMetadata.Builder().setTitle(title).build()

        playRetries = 0
        NetSpeed.reset()
        setBuffering(true)
        // 换集一律回到用户选的常速（长按加速不跨集保留）
        boosting = false
        applyUserSpeed()
        // 这一集上次看到哪儿就接着看，换集时也各有各的进度
        pendingSeek = try {
            shelf.progressOf(ids, e.first)
        } catch (ex: Exception) {
            0L
        }

        val p = player ?: return
        p.setMediaItem(MediaItem.Builder().setUri(e.second).setMediaMetadata(meta).build())
        p.prepare()
        p.playWhenReady = true
        refreshCtl()
        if (!first) showCtl()
    }

    /** 重试用同一个播放器把当前集重新拉一遍 */
    private fun resumeCurrent() {
        val e = eps.getOrNull(curIdx) ?: return
        val p = player ?: return
        setBuffering(true)
        p.setMediaItem(MediaItem.Builder().setUri(e.second).build())
        p.prepare()
        p.playWhenReady = true
    }

    /** 选集弹窗：整部剧铺一张列表，当前集打 ● */
    private fun showEpisodeList() {
        if (eps.size <= 1) {
            flash("只有一集")
            return
        }
        Dialogs.list(
            this,
            "选集（共 ${eps.size} 集，当前 ${eps[curIdx].first}）",
            eps.map { it.first },
            curIdx,
            "取消",
            onPick = { i -> playIndex(i) }
        )
    }

    /** 新的一集写进历史；同一集已有进度的话把进度带过去，别被这条新记录冲掉 */
    private fun addHistory(url: String, epName: String) {
        try {
            val old = shelf.history().firstOrNull { it.ids == ids && it.ep == epName }
            shelf.addHistory(
                HistoryItem(
                    dramaTitle, epName, url, api, ids, pic, System.currentTimeMillis(),
                    old?.posMs ?: 0L, old?.durMs ?: 0L
                )
            )
        } catch (e: Exception) {
            // 历史写失败不该挡播放
        }
    }

    /** 把当前播放位置落到历史里，断点续看就靠它 */
    private fun saveProgress() {
        try {
            // 投屏中播的是电视，进度以电视为准
            if (cast.isActive) {
                if (cast.positionMs > 0 && eps.isNotEmpty()) {
                    shelf.saveProgress(
                        ids, eps[curIdx].first, eps[curIdx].second,
                        cast.positionMs, cast.durationMs
                    )
                }
                return
            }
            val p = player ?: return
            if (eps.isEmpty()) return
            val pos = p.currentPosition
            val dur = p.duration
            if (pos <= 0) return
            shelf.saveProgress(ids, eps[curIdx].first, eps[curIdx].second, pos, if (dur > 0) dur else 0L)
        } catch (e: Exception) {
            // 存进度失败不影响播放
        }
    }

    private fun seekBy(deltaMs: Long) {
        if (cast.isActive) {
            val upTo = if (cast.durationMs > 0) cast.durationMs else Long.MAX_VALUE
            cast.seek((cast.positionMs + deltaMs).coerceIn(0L, upTo))
            scheduleHide()
            return
        }
        val p = player ?: return
        val dur = p.duration
        val upper = if (dur > 0) dur else Long.MAX_VALUE
        p.seekTo((p.currentPosition + deltaMs).coerceIn(0, upper))
        refreshCtl()
        scheduleHide()
    }

    private fun setBuffering(b: Boolean) {
        buffering = b
        pbLoad.visibility = if (b) View.VISIBLE else View.GONE
        tvLoad.visibility = if (b) View.VISIBLE else View.GONE
        if (!b) tvLoad.text = ""
        refreshSpeed()
    }

    private fun refreshCtl() {
        if (cast.isActive) {
            // 投屏中：进度、时长、播放状态全来自电视那边
            if (cast.durationMs > 0) {
                timeBar.setDuration(cast.durationMs)
                if (!scrubbing) {
                    timeBar.setPosition(cast.positionMs.coerceAtMost(cast.durationMs))
                    tvTime.text = fmt(cast.positionMs) + "/" + fmt(cast.durationMs)
                }
            } else {
                tvTime.text = "--:--/--:--"
            }
            timeBar.setBufferedPosition(0L)
            btnPlay.text = if (cast.playing) "暂停" else "播放"
            btnSpeed.text = Playback.speedLabel(userSpeed)
            return
        }
        val p = player ?: return
        val dur = p.duration
        if (dur > 0) {
            timeBar.setDuration(dur)
            if (!scrubbing) {
                timeBar.setPosition(p.currentPosition.coerceAtMost(dur))
                tvTime.text = fmt(p.currentPosition) + "/" + fmt(dur)
            }
            timeBar.setBufferedPosition(p.bufferedPosition)
        } else {
            tvTime.text = "--:--/--:--"
        }
        btnPlay.text = if (p.isPlaying) "暂停" else "播放"
        btnSpeed.text = Playback.speedLabel(userSpeed)
    }

    /** 用户选的常速倍速落到播放器上；正处在长按 3 倍速时不覆盖 */
    private fun applyUserSpeed() {
        if (boosting) return
        player?.setPlaybackSpeed(userSpeed)
        btnSpeed.text = Playback.speedLabel(userSpeed)
    }

    /** 倍速选择：0.5× ~ 3×，选完即时生效并记住，换集 / 下次打开都沿用 */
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
                flash("倍速 " + Playback.speedLabel(userSpeed))
                scheduleHide()
            }
        )
    }

    private fun refreshSpeed() {
        if (System.currentTimeMillis() < flashUntil) return
        val t = NetSpeed.text(NetSpeed.bytesPerSec)
        tvSpeed.text = if (t.isEmpty()) "" else "↓ " + t
        if (buffering) tvLoad.text = if (t.isEmpty()) "缓冲中…" else "缓冲中 · " + t
    }

    /** 短暂提示，1.6 秒后回到网速显示 */
    private fun flash(msg: String) {
        flashUntil = System.currentTimeMillis() + 1600
        tvSpeed.text = msg
        ui.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            flashUntil = 0
            refreshSpeed()
        }, 1700)
    }

    private fun showCtl() {
        ui.removeCallbacks(hideCtl)
        if (layCtl.visibility == View.VISIBLE) {
            scheduleHide()
            return
        }
        layCtl.visibility = View.VISIBLE
        layCtl.alpha = 0f
        layCtl.animate().alpha(1f).setDuration(150).start()
        if (!UiMode.isPhoneNow(this)) btnPlay.requestFocus()
        refreshCtl()
        scheduleHide()
    }

    private fun toggleCtl() {
        if (layCtl.visibility == View.VISIBLE) hideCtlNow() else showCtl()
    }

    private fun hideCtlSoon() {
        ui.removeCallbacks(hideCtl)
        ui.postDelayed(hideCtl, 3500)
    }

    private fun scheduleHide() {
        ui.removeCallbacks(hideCtl)
        // TV：控制条常驻。遥控器焦点在里面，自动收起会把焦点一起带走，之后整屏按不动
        if (!UiMode.isPhoneNow(this)) return
        ui.postDelayed(hideCtl, 6000)
    }

    private fun hideCtlNow() {
        // 焦点还在控制条上就先别藏，不然遥控器不知道该往哪走
        if (layCtl.hasFocus()) {
            ui.removeCallbacks(hideCtl)
            ui.postDelayed(hideCtl, 4000)
            return
        }
        layCtl.animate().cancel()
        layCtl.animate().alpha(0f).setDuration(150).withEndAction {
            if (!isFinishing && !isDestroyed && layCtl.alpha == 0f) {
                layCtl.visibility = View.GONE
            }
        }.start()
    }

    private fun showError(msg: String) {
        tvError.text = msg
        tvError.visibility = View.VISIBLE
    }

    /** 遥控器按键：控制条藏着时，先按一次把它唤出来；菜单键切完整 / 铺满 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) return super.onKeyDown(keyCode, event)
        // 遥控器上的播放 / 快进 / 快退硬键：不管焦点在哪都直接作用于播放器
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (cast.isActive) cast.toggle() else player?.let { if (it.isPlaying) it.pause() else it.play() }
                refreshCtl()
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
        if (layCtl.visibility != View.VISIBLE) {
            showCtl()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            fitMode = !fitMode
            playerView.resizeMode = if (fitMode) {
                AspectRatioFrameLayout.RESIZE_MODE_FIT
            } else {
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
            flash(if (fitMode) "画面：完整" else "画面：铺满")
            scheduleHide()
            return true
        }
        scheduleHide()
        return super.onKeyDown(keyCode, event)
    }

    /**
     * 电视上进度条要能被遥控器选中：左右键 10 秒一档（按住连发 30 秒），OK 播放 / 暂停。
     * 进度条本身是普通 View，不接这一层电视上就调不了进度。
     */
    private fun bindTvSeek(bar: DefaultTimeBar) {
        bar.isFocusable = true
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
                    if (cast.isActive) cast.toggle() else player?.let { if (it.isPlaying) it.pause() else it.play() }
                    refreshCtl()
                    true
                }
                else -> false
            }
        }
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "00:00"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) {
            String.format("%d:%02d:%02d", h, m, s)
        } else {
            String.format("%02d:%02d", m, s)
        }
    }

    override fun onResume() {
        super.onResume()
        syncKeepAwake()
        ui.post(tick)
        // 进后台前在播的，回来接着播；本来就是手动暂停的，不强行拉起
        // 投屏中则不拉本机播放器，否则手机和电视两边同时出声
        if (wasPlaying && !cast.isActive) player?.play()
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
        // 退到后台就不占着亮屏，交回系统
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 手势里的加速状态别留着，回来还是用户选的常速
        boosting = false
        player?.setPlaybackSpeed(userSpeed)
        ui.removeCallbacks(tick)
    }

    override fun onStop() {
        super.onStop()
        // 退到后台先暂停并记下状态；回来在 onResume 按记录恢复，
        // 不会因为切了一趟后台就被打断成暂停
        wasPlaying = player?.isPlaying == true
        player?.pause()
    }

    override fun onDestroy() {
        saveProgress()
        // 退出播放页就把电视那边停掉，不然它会一直放着没人管
        cast.stopSilently()
        ui.removeCallbacks(tick)
        ui.removeCallbacks(hideCtl)
        player?.release()
        player = null
        super.onDestroy()
    }

    private companion object {
        /** 长按加速的倍数 */
        const val SPEED_BOOST = 3f
        /** 横向滑过整屏宽对应的时长：90 秒，挪一半屏就是 45 秒 */
        const val SPAN_MS = 90_000f
    }
}
