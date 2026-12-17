package com.local.sleeptalk

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

// 安全替换颜色透明度（兼容全版本）
private fun withAlpha(color: Int, alpha: Int): Int {
    return (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}

// 两个颜色按比例插值
private fun blendColor(c1: Int, c2: Int, f: Float): Int {
    val t = f.coerceIn(0f, 1f)
    val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t).toInt()
    val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t).toInt()
    val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t).toInt()
    val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t).toInt()
    return Color.argb(a, r, g, b)
}

class MainActivity : Activity() {

    private lateinit var bgImage: ImageView
    private lateinit var bgDim: View
    private lateinit var pageHost: PageHost
    private lateinit var navBar: LiquidGlassNavBar

    private lateinit var pageListen: ScrollView
    private lateinit var pageRecordings: ScrollView
    private lateinit var pageSettings: ScrollView
    private lateinit var pageAppearance: ScrollView

    // 监听页
    private lateinit var statusPill: TextView
    private lateinit var statusDetail: TextView
    private lateinit var liveWave: LiveWaveformView
    private lateinit var volumeText: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var statCountText: TextView
    private lateinit var statSensText: TextView
    private lateinit var statSilenceText: TextView
    private lateinit var homeSummaryText: TextView

    // 录音页
    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView
    private lateinit var playerScrub: WaveformScrubView
    private lateinit var playPauseBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var autoNextBtn: Button
    private lateinit var listStatsText: TextView
    private lateinit var filterFavBtn: Button
    private lateinit var recordingsContainer: LinearLayout

    // 设置页
    private lateinit var sensitivityValueText: TextView
    private lateinit var sensitivitySlider: GlassSlider
    private lateinit var thresholdText: TextView
    private lateinit var calibrateBtn: Button
    private lateinit var filterSwitch: Switch

    // 外观页
    private lateinit var bgStatusText: TextView

    // 播放状态
    private var player: MediaPlayer? = null
    private var currentItem: AudioItem? = null
    private var isPrepared = false
    private var isPlaying = false
    private var playbackSpeed = 1.0f
    private var autoNext = true
    private var isUserSeeking = false

    private var allItems: List<AudioItem> = emptyList()
    private var displayedItems: List<AudioItem> = emptyList()
    private var showFavoritesOnly = false
    private var lastKnownCount = -1

    // 刷新节流状态
    private var lastRunningState = -1
    private var lastDetailRunning = false
    private var lastDetailTick = 0L
    private var hasDetailIdle = false
    private var lastRms = -1
    private var lastThreshold = -1
    private var lastSensShown = -1
    private var lastSilShown = -1
    private var lastSummaryKey = -1
    private var bgLoadSerial = 0

    private val glassCards = mutableListOf<View>()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    private var accent = Color.parseColor("#38BDF8")
    private val accentPresets = intArrayOf(
        Color.parseColor("#38BDF8"),
        Color.parseColor("#A78BFA"),
        Color.parseColor("#34D399"),
        Color.parseColor("#FBBF24"),
        Color.parseColor("#FB7185")
    )

    private val bgDark = Color.parseColor("#050B12")
    private val bgDark2 = Color.parseColor("#0B1D2B")
    private val cardBg = Color.parseColor("#B3122838")
    private val cardStroke = Color.argb(90, 255, 255, 255)
    private val green = Color.parseColor("#34D399")
    private val red = Color.parseColor("#FB7185")
    private val amber = Color.parseColor("#FBBF24")
    private val textMain = Color.parseColor("#F8FAFC")
    private val textSub = Color.parseColor("#B6C7D6")

    private val versionTag: String by lazy { readVersionTag() }

    private data class AudioItem(
        val key: String,
        val uri: Uri?,
        val path: String?,
        val name: String,
        val timeMs: Long,
        val durationMs: Long,
        val sizeBytes: Long,
        val isFavorite: Boolean
    )

    private val updater = object : Runnable {
        override fun run() {
            val running = RecorderService.isRunning
            val count = RecorderService.recordCount
            val rms = RecorderService.currentRms
            val threshold = sensitivityToThreshold(sensitivitySlider.intValue()).coerceAtLeast(1)

            if (running != lastDetailRunning) {
                lastDetailRunning = running
                lastRunningState = -1
                hasDetailIdle = false
            }

            val state = if (running) 1 else 0
            if (state != lastRunningState) {
                lastRunningState = state
                if (running) {
                    statusPill.text = "● 监听中"
                    statusPill.setTextColor(green)
                    statusPill.background = roundedBg(withAlpha(green, 45), 20f, green, 1f)
                    startBtn.isEnabled = false
                    startBtn.alpha = 0.45f
                    stopBtn.isEnabled = true
                    stopBtn.alpha = 1f
                } else {
                    statusPill.text = "○ 未监听"
                    statusPill.setTextColor(textSub)
                    statusPill.background = roundedBg(Color.argb(70, 27, 51, 66), 20f, cardStroke, 1f)
                    startBtn.isEnabled = true
                    startBtn.alpha = 1f
                    stopBtn.isEnabled = false
                    stopBtn.alpha = 0.45f
                }
            }

            if (running) {
                val nowTick = SystemClock.elapsedRealtime()
                if (nowTick - lastDetailTick > 400L) {
                    lastDetailTick = nowTick
                    val elapsed = (nowTick - RecorderService.listeningStartMs).coerceAtLeast(0L)
                    statusDetail.text = "已监听 ${fmtTime(elapsed)} · 本次保存 $count 段"
                }
            } else if (!hasDetailIdle) {
                hasDetailIdle = true
                statusDetail.text = "点「开始监听」后可直接熄屏"
            }

            val ratio = (rms.toFloat() / threshold.toFloat()).coerceIn(0f, 1f)
            liveWave.push(ratio)
            if (rms != lastRms || threshold != lastThreshold) {
                lastRms = rms
                lastThreshold = threshold
                volumeText.text = "实时音量 RMS $rms   ·   触发阈值 $threshold"
            }

            if (count != lastKnownCount) {
                lastKnownCount = count
                statCountText.text = "本次\n$count 段"
                if (count > 0) refreshRecordings()
            }

            val sensNow = sensitivitySlider.intValue()
            if (sensNow != lastSensShown) {
                lastSensShown = sensNow
                statSensText.text = "灵敏度\n$sensNow"
            }

            val silNow = prefs.getInt("silence", 4)
            if (silNow != lastSilShown) {
                lastSilShown = silNow
                statSilenceText.text = "静音截止\n${silNow}秒"
            }

            val holdMin = prefs.getInt("holdoff", 0)
            val maxSec = prefs.getInt("max_clip_sec", 30)
            val autoH = prefs.getInt("auto_stop_hours", 0)
            val filterOn = prefs.getBoolean("filter", true)
            val key = holdMin * 100000 + maxSec * 1000 + autoH * 10 + (if (filterOn) 1 else 0)
            if (key != lastSummaryKey) {
                lastSummaryKey = key
                homeSummaryText.text = "启动延迟 $holdMin 分钟   ·   单段最长 $maxSec 秒\n" +
                    "自动停止 ${if (autoH == 0) "关闭" else "${autoH} 小时"}   ·   杂音过滤 ${if (filterOn) "开启" else "关闭"}"
            }

            handler.postDelayed(this, 120)
        }
    }

    private val playerUpdater = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && isPrepared) {
                try {
                    val pos = p.currentPosition
                    val dur = p.duration
                    if (dur > 0) {
                        if (!isUserSeeking) {
                            playerScrub.setProgress(pos.toFloat() / dur.toFloat())
                        }
                        playerTime.text = "${fmtTime(pos.toLong())} / ${fmtTime(dur.toLong())}"
                    }
                } catch (_: Throwable) {}
            }
            handler.postDelayed(this, 50)
        }
    }

    @Suppress("DEPRECATION")
    private fun readVersionTag(): String {
        return try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val vn = info.versionName ?: "?"
            val vc: Long = if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
            "v$vn · $vc"
        } catch (_: Throwable) {
            "v?"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        accent = prefs.getInt("accent_color", accentPresets[0])

        window.statusBarColor = bgDark
        window.navigationBarColor = Color.parseColor("#050B12")

        val root = FrameLayout(this)

        bgImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(bgImage)

        bgDim = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(bgDim)

        pageHost = PageHost(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(pageHost)

        navBar = LiquidGlassNavBar(this).apply {
            accentColor = accent
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(86)
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(18), 0, dp(18), dp(10))
            }
        }
        root.addView(navBar)

        pageListen = buildListenPage()
        pageRecordings = buildRecordingsPage()
        pageSettings = buildSettingsPage()
        pageAppearance = buildAppearancePage()

        pageHost.addPage(pageListen)
        pageHost.addPage(pageRecordings)
        pageHost.addPage(pageSettings)
        pageHost.addPage(pageAppearance)

        // 拖动：导航栏每帧 progress 直接驱动页面 1:1 跟手
        navBar.onProgress = { p ->
            pageHost.setPosFromNav(p)
        }
        // 轻点：页面立即切换（不穿页），只有胶囊飞过去
        navBar.onTabTap = { idx ->
            pageHost.snapTo(idx)
        }

        setContentView(root)

        loadBackgroundSettings()
        applyGlassOpacity(prefs.getInt("glass_alpha", 88))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
            }
        }

        refreshRecordings()
    }

    // ================= 页面 1：监听 =================
    private fun buildListenPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("监听中心", "DREAMVOICE STUDIO · $versionTag"))

        val hero = makeGlassCard()
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(makeText("实时监听", 15, textMain).apply {
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        statusPill = TextView(this).apply {
            text = "○ 未监听"
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = roundedBg(Color.argb(70, 27, 51, 66), 20f, cardStroke, 1f)
            setTextColor(textSub)
        }
        topRow.addView(statusPill)
        hero.addView(topRow)

        statusDetail = makeText("点「开始监听」后可直接熄屏", 13, textSub)
        hero.addView(statusDetail)

        liveWave = LiveWaveformView(this).apply {
            accentColor = accent
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(92)
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(6)
            }
        }
        hero.addView(liveWave)

        volumeText = makeText("实时音量 RMS 0 · 触发阈值 0", 12, textSub)
        hero.addView(volumeText)

        hero.addView(space(14))
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = makePrimaryButton("开始监听", accent, Color.parseColor("#04131C")) {
            if (hasAudioPermission()) startRecorderService() else requestPermissionsCompat()
        }
        startBtn.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(8) }
        stopBtn = makePrimaryButton("停止监听", withAlpha(red, 50), red) {
            stopService(Intent(this@MainActivity, RecorderService::class.java))
            RecorderService.isRunning = false
            Toast.makeText(this@MainActivity, "已停止监听", Toast.LENGTH_SHORT).show()
            refreshRecordings()
        }
        stopBtn.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f)
        btnRow.addView(startBtn)
        btnRow.addView(stopBtn)
        hero.addView(btnRow)
        root.addView(hero)

        val statRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(4)
            }
        }
        statCountText = makeStatCard(statRow, "本次\n0 段")
        statSensText = makeStatCard(statRow, "灵敏度\n60")
        statSilenceText = makeStatCard(statRow, "静音截止\n4秒")
        root.addView(statRow)

        val summaryCard = makeGlassCard()
        summaryCard.addView(makeSectionTitle("当前策略"))
        homeSummaryText = makeText("", 13, textSub)
        summaryCard.addView(homeSummaryText)
        root.addView(summaryCard)

        val tipCard = makeGlassCard()
        tipCard.addView(makeSectionTitle("交互提示"))
        tipCard.addView(
            makeText(
                "• 直接轻点底部液态玻璃按钮切换页面\n" +
                    "• 按住底部玻璃栏左右拖动，页面与胶囊 1:1 实时跟手\n" +
                    "• 松开后按速度惯性吸附，带果冻回弹\n" +
                    "• 录音保存在：内部存储/Music/SleepTalk/（.wav）",
                13,
                textSub
            )
        )
        root.addView(tipCard)

        return scroll
    }

    private fun makeStatCard(parent: LinearLayout, text: String): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(12), dp(6), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.argb(150, 30, 58, 82), Color.argb(120, 14, 32, 48))
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
        }
        parent.addView(tv)
        return tv
    }

    // ================= 页面 2：录音 =================
    private fun buildRecordingsPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("录音工坊", "WAVEFORM PLAYER · $versionTag"))

        val playerCard = makeGlassCard()
        playerCard.addView(makeSectionTitle("内置播放器"))

        playerTitle = makeText("未选择录音", 14, textMain)
        playerCard.addView(playerTitle)

        playerTime = makeText("00:00 / 00:00", 12, textSub)
        playerCard.addView(playerTime)

        playerScrub = WaveformScrubView(this).apply {
            accentColor = accent
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(88)
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(6)
            }
            onSeekStart = { isUserSeeking = true }
            onSeekEnd = { isUserSeeking = false }
            onSeek = { frac ->
                try {
                    val dur = player?.duration ?: 0
                    if (dur > 0) {
                        player?.seekTo((frac * dur).toInt())
                        playerTime.text = "${fmtTime((frac * dur).toLong())} / ${fmtTime(dur.toLong())}"
                    }
                } catch (_: Throwable) {}
            }
        }
        playerCard.addView(playerScrub)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeRowButton("−5秒") { seekRelative(-5000) })
        playPauseBtn = makeRowButton("▶ 播放") { togglePlayPause() }
        row1.addView(playPauseBtn)
        row1.addView(makeRowButton("+5秒") { seekRelative(5000) })
        row1.addView(makeRowButton("停止") {
            stopPlaybackInternal()
            renderList()
        })
        playerCard.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        speedBtn = makeRowButton("倍速 1.0x") {
            playbackSpeed = when (playbackSpeed) {
                1.0f -> 1.5f
                1.5f -> 2.0f
                else -> 1.0f
            }
            speedBtn.text = "倍速 ${playbackSpeed}x"
            if (isPlaying) player?.let { applySpeed(it) }
        }
        row2.addView(speedBtn)
        autoNextBtn = makeRowButton("自动连播：开") {
            autoNext = !autoNext
            autoNextBtn.text = if (autoNext) "自动连播：开" else "自动连播：关"
        }
        row2.addView(autoNextBtn)
        playerCard.addView(row2)
        root.addView(playerCard)

        val listCard = makeGlassCard()
        listCard.addView(makeSectionTitle("录音库"))

        listStatsText = makeText("共 0 段", 12, textSub)
        listCard.addView(listStatsText)

        val ctrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filterFavBtn = makeRowButton("显示：全部") {
            showFavoritesOnly = !showFavoritesOnly
            filterFavBtn.text = if (showFavoritesOnly) "显示：仅收藏" else "显示：全部"
            renderList()
        }
        ctrlRow.addView(filterFavBtn)
        ctrlRow.addView(makeRowButton("刷新列表") {
            refreshRecordings()
            Toast.makeText(this@MainActivity, "已刷新", Toast.LENGTH_SHORT).show()
        })
        listCard.addView(ctrlRow)

        recordingsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        listCard.addView(recordingsContainer)
        root.addView(listCard)

        return scroll
    }

    // ================= 页面 3：设置 =================
    private fun buildSettingsPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("参数调校", "PRECISION AUDIO ENGINE · $versionTag"))

        val sensCard = makeGlassCard()
        sensCard.addView(makeSectionTitle("灵敏度与环境校准"))

        sensitivityValueText = makeText("灵敏度：${prefs.getInt("sens", 60)}", 13, textMain)
        sensCard.addView(sensitivityValueText)

        sensitivitySlider = makeGlassSlider(
            minVal = 0f,
            maxVal = 100f,
            init = prefs.getInt("sens", 60).toFloat(),
            step = 1f
        ) { v ->
            prefs.edit().putInt("sens", v).apply()
            sensitivityValueText.text = "灵敏度：$v"
            thresholdText.text = "触发阈值：${sensitivityToThreshold(v)}（安静时 RMS 通常 < 200）"
        }
        sensCard.addView(sensitivitySlider)

        thresholdText = makeText(
            "触发阈值：${sensitivityToThreshold(sensitivitySlider.intValue())}（安静时 RMS 通常 < 200）",
            12,
            textSub
        )
        sensCard.addView(thresholdText)

        calibrateBtn = makeSmallButton("测 3 秒环境音，自动设定灵敏度") {
            calibrateEnvironment()
        }
        calibrateBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(44)
        ).apply { topMargin = dp(6) }
        sensCard.addView(calibrateBtn)
        root.addView(sensCard)

        val ruleCard = makeGlassCard()
        ruleCard.addView(makeSectionTitle("分段与自动停止"))

        val holdLabel = makeText("启动延迟：${prefs.getInt("holdoff", 0)} 分钟", 13, textMain)
        ruleCard.addView(holdLabel)
        ruleCard.addView(makeGlassSlider(0f, 30f, prefs.getInt("holdoff", 0).toFloat(), 1f) { v ->
            prefs.edit().putInt("holdoff", v).apply()
            holdLabel.text = "启动延迟：$v 分钟"
        })

        val silLabel = makeText("安静结束片段：${prefs.getInt("silence", 4)} 秒", 13, textMain)
        ruleCard.addView(silLabel)
        ruleCard.addView(makeGlassSlider(2f, 15f, prefs.getInt("silence", 4).toFloat(), 1f) { v ->
            prefs.edit().putInt("silence", v).apply()
            silLabel.text = "安静结束片段：$v 秒"
        })

        val maxLabel = makeText("单段最长：${prefs.getInt("max_clip_sec", 30)} 秒", 13, textMain)
        ruleCard.addView(maxLabel)
        ruleCard.addView(makeGlassSlider(10f, 120f, prefs.getInt("max_clip_sec", 30).toFloat(), 5f) { v ->
            prefs.edit().putInt("max_clip_sec", v).apply()
            maxLabel.text = "单段最长：$v 秒"
        })

        val initAuto = prefs.getInt("auto_stop_hours", 0)
        val autoLabel = makeText(
            if (initAuto == 0) "自动停止：不自动停止" else "自动停止：$initAuto 小时后停止",
            13,
            textMain
        )
        ruleCard.addView(autoLabel)
        ruleCard.addView(makeGlassSlider(0f, 12f, initAuto.toFloat(), 1f) { v ->
            prefs.edit().putInt("auto_stop_hours", v).apply()
            autoLabel.text = if (v == 0) "自动停止：不自动停止" else "自动停止：$v 小时后停止"
        })
        root.addView(ruleCard)

        val filterCard = makeGlassCard()
        filterCard.addView(makeSectionTitle("杂音过滤"))

        val initMinTenths = (prefs.getInt("min_clip_ms", 800) / 100).coerceIn(3, 30)
        val minLabel = makeText(
            String.format(Locale.US, "最小有效片段：%.1f 秒", initMinTenths / 10.0),
            13,
            textMain
        )
        filterCard.addView(minLabel)
        filterCard.addView(makeGlassSlider(3f, 30f, initMinTenths.toFloat(), 1f) { v ->
            prefs.edit().putInt("min_clip_ms", v * 100).apply()
            minLabel.text = String.format(Locale.US, "最小有效片段：%.1f 秒", v / 10.0)
        })

        filterSwitch = Switch(this).apply {
            text = "过滤低音量 / 短促杂音"
            textSize = 13f
            setTextColor(textMain)
            isChecked = prefs.getBoolean("filter", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("filter", checked).apply()
            }
        }
        filterCard.addView(space(6))
        filterCard.addView(filterSwitch)
        root.addView(filterCard)

        return scroll
    }

    // ================= 页面 4：外观 =================
    private fun buildAppearancePage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("外观工坊", "LIQUID GLASS UI · $versionTag"))

        val themeCard = makeGlassCard()
        themeCard.addView(makeSectionTitle("主题强调色"))
        val dotsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        for (c in accentPresets) {
            val dot = View(this).apply {
                background = roundedBg(
                    c,
                    20f,
                    if (c == accent) Color.WHITE else Color.argb(80, 255, 255, 255),
                    if (c == accent) 2f else 1f
                )
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                    marginEnd = dp(12)
                }
                setOnClickListener {
                    prefs.edit().putInt("accent_color", c).apply()
                    recreate()
                }
            }
            dotsRow.addView(dot)
        }
        themeCard.addView(dotsRow)
        root.addView(themeCard)

        val bgCard = makeGlassCard()
        bgCard.addView(makeSectionTitle("自定义背景图片"))

        bgStatusText = makeText("当前：默认深色渐变", 13, textSub)
        bgCard.addView(bgStatusText)

        val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pickRow.addView(makeRowButton("从相册选择图片") { pickBackgroundImage() })
        pickRow.addView(makeRowButton("恢复默认背景") { clearBackgroundImage() })
        bgCard.addView(space(6))
        bgCard.addView(pickRow)

        val dimVal = prefs.getInt("bg_dim", 45)
        val dimLabel = makeText("背景暗化遮罩：$dimVal%", 13, textMain)
        bgCard.addView(space(10))
        bgCard.addView(dimLabel)
        bgCard.addView(makeGlassSlider(0f, 85f, dimVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("bg_dim", v).apply()
            dimLabel.text = "背景暗化遮罩：$v%"
            applyBackgroundSettings()
        })
        root.addView(bgCard)

        val glassCard = makeGlassCard()
        glassCard.addView(makeSectionTitle("液态玻璃质感"))

        val glassVal = prefs.getInt("glass_alpha", 88)
        val glassLabel = makeText("玻璃通透度：$glassVal%", 13, textMain)
        glassCard.addView(glassLabel)
        glassCard.addView(makeGlassSlider(35f, 100f, glassVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("glass_alpha", v).apply()
            glassLabel.text = "玻璃通透度：$v%"
            applyGlassOpacity(v)
        })

        glassCard.addView(space(8))
        glassCard.addView(
            makeText(
                "底部导航为液态玻璃材质：\n" +
                    "• 轻点任意按钮立即稳定切换到对应页\n" +
                    "• 按住左右拖动，页面与胶囊 1:1 跟手\n" +
                    "• 松手按速度惯性 + 弹簧果冻回弹吸附\n" +
                    "• 仅在底部导航栏内横向拖动才会切页",
                12,
                textSub
            )
        )
        root.addView(glassCard)

        return scroll
    }

    // ================= 背景与玻璃 =================
    private fun getBgFile(): File = File(filesDir, "custom_bg.img")

    private fun pickBackgroundImage() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            startActivityForResult(intent, REQ_PICK_BG)
        } catch (_: Throwable) {
            try {
                val fallback = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
                startActivityForResult(Intent.createChooser(fallback, "选择背景图片"), REQ_PICK_BG)
            } catch (e: Throwable) {
                Toast.makeText(this, "无法打开相册：${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_BG && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(getBgFile()).use { out ->
                            input.copyTo(out)
                        }
                    }
                    Toast.makeText(this, "背景图片已设置", Toast.LENGTH_SHORT).show()
                    loadBackgroundSettings()
                } catch (e: Throwable) {
                    Toast.makeText(this, "保存图片失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun clearBackgroundImage() {
        val f = getBgFile()
        if (f.exists()) f.delete()
        Toast.makeText(this, "已恢复默认深色背景", Toast.LENGTH_SHORT).show()
        loadBackgroundSettings()
    }

    private fun loadBackgroundSettings() {
        bgLoadSerial++
        val serial = bgLoadSerial
        val f = getBgFile()
        if (!f.exists()) {
            bgImage.setImageDrawable(null)
            bgImage.visibility = View.GONE
            if (::bgStatusText.isInitialized) bgStatusText.text = "当前：默认深色渐变"
            applyBackgroundSettings()
            return
        }
        // 后台解码，避免大图卡主线程
        Thread {
            val bmp: Bitmap? = try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, opts)
                var sample = 1
                while (opts.outWidth / sample > 1920 || opts.outHeight / sample > 1920) sample *= 2
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(f.absolutePath, decodeOpts)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (isFinishing || serial != bgLoadSerial) return@runOnUiThread
                if (bmp != null) {
                    bgImage.setImageBitmap(bmp)
                    bgImage.visibility = View.VISIBLE
                    if (::bgStatusText.isInitialized) bgStatusText.text = "当前：自定义相册图片"
                } else {
                    bgImage.setImageDrawable(null)
                    bgImage.visibility = View.GONE
                    if (::bgStatusText.isInitialized) bgStatusText.text = "当前：默认深色渐变"
                }
                applyBackgroundSettings()
            }
        }.start()
    }

    private fun applyBackgroundSettings() {
        val hasImage = bgImage.visibility == View.VISIBLE && bgImage.drawable != null
        val dimPct = prefs.getInt("bg_dim", 45)

        if (hasImage) {
            val alpha = (dimPct * 255 / 100).coerceIn(0, 235)
            bgDim.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(alpha, 4, 10, 18), Color.argb((alpha * 0.72f).toInt(), 4, 10, 18))
            )
        } else {
            bgDim.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(bgDark, bgDark2)
            )
        }
    }

    private fun applyGlassOpacity(pct: Int) {
        val alphaVal = (pct * 255 / 100).coerceIn(90, 255)
        for (v in glassCards) {
            val bg = v.background?.mutate()
            if (bg != null) {
                bg.alpha = alphaVal
                v.background = bg
            }
        }
        navBar.setGlassAlpha(pct)
    }

    // ================= 列表与播放器 =================
    private fun refreshRecordings() {
        val items = mutableListOf<AudioItem>()
        val favorites = prefs.getStringSet("favorites", emptySet()) ?: emptySet()

        try {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE
            )
            val selection: String
            val selectionArgs: Array<String>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
                selectionArgs = arrayOf("%Music/SleepTalk%")
            } else {
                selection = "${MediaStore.Audio.Media.DATA} LIKE ?"
                selectionArgs = arrayOf("%Music/SleepTalk%")
            }

            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val dateIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                if (idIdx < 0) return@use

                while (cursor.moveToNext() && items.size < 200) {
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0) (cursor.getString(nameIdx) ?: "sleep_$id.wav") else "sleep_$id.wav"
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) * 1000L else 0L
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    var dur = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    if (dur <= 0 && size > 44) dur = ((size - 44) / 32.0).toLong()
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val key = "uri:$id"
                    items.add(AudioItem(key, uri, null, name, dateMs, dur, size, favorites.contains(key)))
                }
            }
        } catch (_: Throwable) {}

        try {
            val dir = getExternalFilesDir("Recordings")
            if (dir != null && dir.exists()) {
                val files = dir.listFiles { f ->
                    f.isFile && f.name.endsWith(".wav", ignoreCase = true)
                }?.sortedByDescending { it.lastModified() } ?: emptyList()
                for (f in files) {
                    if (items.size >= 200) break
                    val key = "file:${f.absolutePath}"
                    val size = f.length()
                    val dur = if (size > 44) ((size - 44) / 32.0).toLong() else 0L
                    items.add(AudioItem(key, null, f.absolutePath, f.name, f.lastModified(), dur, size, favorites.contains(key)))
                }
            }
        } catch (_: Throwable) {}

        items.sortByDescending { it.timeMs }
        allItems = items
        renderList()
    }

    private fun renderList() {
        displayedItems = if (showFavoritesOnly) allItems.filter { it.isFavorite } else allItems
        val totalDur = allItems.sumOf { it.durationMs }
        listStatsText.text = "共 ${allItems.size} 段 · 总时长 ${fmtTime(totalDur)} · 当前显示 ${displayedItems.size} 段"

        recordingsContainer.removeAllViews()
        if (displayedItems.isEmpty()) {
            recordingsContainer.addView(makeText("还没有符合条件的录音。", 13, textSub))
            return
        }

        for (item in displayedItems.take(100)) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.argb(150, 26, 52, 72), Color.argb(130, 12, 30, 44))
                ).apply {
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), cardStroke)
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(8)
                }
            }

            val isCurrent = currentItem?.key == item.key
            val tag = when {
                isCurrent && isPlaying -> "▶ 播放中"
                isCurrent -> "⏸ 已暂停"
                item.isFavorite -> "★ 已收藏"
                else -> ""
            }

            card.addView(
                makeText(
                    "${fmtDate(item.timeMs)} · ${fmtTime(item.durationMs)} · ${fmtSize(item.sizeBytes)} $tag",
                    11,
                    if (isCurrent) amber else textSub
                )
            )
            card.addView(makeText(item.name, 14, textMain))

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(makeRowButton(if (isCurrent && isPlaying) "⏸ 暂停" else "▶ 播放") {
                playItem(item)
            })
            row.addView(makeRowButton(if (item.isFavorite) "★ 已收藏" else "☆ 收藏") {
                toggleFavorite(item)
            })
            row.addView(makeRowButton("分享") {
                shareItem(item)
            })
            row.addView(makeRowButton("删除") {
                confirmDelete(item)
            })
            card.addView(row)
            recordingsContainer.addView(card)
        }
    }

    private fun playItem(item: AudioItem) {
        if (currentItem?.key == item.key && player != null) {
            togglePlayPause()
            return
        }
        stopPlaybackInternal()

        var p: MediaPlayer? = null
        try {
            val mp = MediaPlayer()
            p = mp
            val uri = item.uri
            val path = item.path
            if (uri != null) {
                mp.setDataSource(this, uri)
            } else if (path != null) {
                mp.setDataSource(path)
            } else {
                mp.release()
                return
            }

            mp.prepare()
            mp.setOnCompletionListener {
                handler.post {
                    if (autoNext) playNext() else {
                        stopPlaybackInternal()
                        renderList()
                    }
                }
            }

            player = mp
            currentItem = item
            isPrepared = true
            isPlaying = true
            applySpeed(mp)
            mp.start()

            playerScrub.setSeed(item.name.hashCode())
            playerScrub.setProgress(0f)
            loadWaveform(item)
            playerTitle.text = "正在播放：${item.name}"
            playPauseBtn.text = "⏸ 暂停"
            renderList()
        } catch (e: Throwable) {
            try { p?.release() } catch (_: Throwable) {}
            stopPlaybackInternal()
            Toast.makeText(this, "播放失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // 读取真实 WAV 波形（后台线程）
    private fun loadWaveform(item: AudioItem) {
        val key = item.key
        val uri = item.uri
        val path = item.path
        Thread {
            val amps = WavReader.readWaveform(this, uri, path, 64)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (currentItem?.key != key) return@runOnUiThread
                if (amps != null && amps.isNotEmpty()) {
                    playerScrub.setWave(amps)
                } else {
                    playerScrub.setSeed(item.name.hashCode())
                }
            }
        }.start()
    }

    private fun playNext() {
        val list = displayedItems.ifEmpty { allItems }
        val curKey = currentItem?.key
        val idx = list.indexOfFirst { it.key == curKey }
        val next = if (idx >= 0 && idx + 1 < list.size) list[idx + 1] else null
        if (next != null) {
            playItem(next)
        } else {
            stopPlaybackInternal()
            renderList()
        }
    }

    private fun togglePlayPause() {
        val p = player ?: return
        try {
            if (isPlaying) {
                p.pause()
                isPlaying = false
                playPauseBtn.text = "▶ 播放"
            } else {
                p.start()
                applySpeed(p)
                isPlaying = true
                playPauseBtn.text = "⏸ 暂停"
            }
            renderList()
        } catch (_: Throwable) {}
    }

    private fun seekRelative(deltaMs: Int) {
        val p = player ?: return
        try {
            val dur = p.duration
            p.seekTo((p.currentPosition + deltaMs).coerceIn(0, max(0, dur)))
        } catch (_: Throwable) {}
    }

    private fun applySpeed(p: MediaPlayer) {
        try {
            val params = p.playbackParams
            params.setSpeed(playbackSpeed)
            p.playbackParams = params
        } catch (_: Throwable) {}
    }

    private fun stopPlaybackInternal() {
        try { player?.stop() } catch (_: Throwable) {}
        try { player?.release() } catch (_: Throwable) {}
        player = null
        currentItem = null
        isPrepared = false
        isPlaying = false
        if (::playPauseBtn.isInitialized) playPauseBtn.text = "▶ 播放"
        if (::playerTitle.isInitialized) playerTitle.text = "未选择录音"
        if (::playerTime.isInitialized) playerTime.text = "00:00 / 00:00"
        if (::playerScrub.isInitialized) {
            playerScrub.setSeed(42)
            playerScrub.setProgress(0f)
        }
    }

    private fun toggleFavorite(item: AudioItem) {
        val set = (prefs.getStringSet("favorites", emptySet()) ?: emptySet()).toMutableSet()
        if (set.contains(item.key)) set.remove(item.key) else set.add(item.key)
        prefs.edit().putStringSet("favorites", set).apply()
        val fav = set.contains(item.key)
        allItems = allItems.map { if (it.key == item.key) it.copy(isFavorite = fav) else it }
        renderList()
    }

    private fun confirmDelete(item: AudioItem) {
        AlertDialog.Builder(this)
            .setTitle("删除录音")
            .setMessage("确定删除 ${item.name} 吗？")
            .setPositiveButton("删除") { _, _ -> deleteItem(item) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteItem(item: AudioItem) {
        if (currentItem?.key == item.key) stopPlaybackInternal()
        try {
            val uri = item.uri
            val path = item.path
            if (uri != null) {
                contentResolver.delete(uri, null, null)
            } else if (path != null) {
                File(path).delete()
            }
        } catch (_: Throwable) {}
        val set = (prefs.getStringSet("favorites", emptySet()) ?: emptySet()).toMutableSet()
        set.remove(item.key)
        prefs.edit().putStringSet("favorites", set).apply()
        refreshRecordings()
    }

    private fun shareItem(item: AudioItem) {
        val uri = item.uri
        if (uri == null) {
            Toast.makeText(this, "该文件不支持直接分享", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/x-wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享录音"))
        } catch (e: Throwable) {
            Toast.makeText(this, "分享失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // ================= 校准与权限 =================
    private fun calibrateEnvironment() {
        if (!hasAudioPermission()) {
            requestPermissionsCompat()
            Toast.makeText(this, "请先授予麦克风权限再校准", Toast.LENGTH_SHORT).show()
            return
        }
        calibrateBtn.isEnabled = false
        calibrateBtn.alpha = 0.6f
        calibrateBtn.text = "正在测 3 秒环境音，请保持安静..."
        Thread {
            var sum = 0.0
            var maxRms = 0
            var samples = 0
            try {
                if (RecorderService.isRunning) {
                    val end = SystemClock.elapsedRealtime() + 3000L
                    while (SystemClock.elapsedRealtime() < end) {
                        val r = RecorderService.currentRms
                        sum += r
                        if (r > maxRms) maxRms = r
                        samples++
                        Thread.sleep(100L)
                    }
                } else {
                    val sampleRate = 16000
                    val frame = 1024
                    val minBuf = AudioRecord.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                    val rec = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        max(minBuf, frame * 8)
                    )
                    if (rec.state == AudioRecord.STATE_INITIALIZED) {
                        try {
                            rec.startRecording()
                            val buf = ShortArray(frame)
                            val end = SystemClock.elapsedRealtime() + 3000L
                            while (SystemClock.elapsedRealtime() < end) {
                                val n = rec.read(buf, 0, frame)
                                if (n > 0) {
                                    var sq = 0.0
                                    for (i in 0 until n) {
                                        val s = buf[i].toInt()
                                        sq += (s * s).toDouble()
                                    }
                                    val r = sqrt(sq / n).toInt()
                                    sum += r
                                    if (r > maxRms) maxRms = r
                                    samples++
                                }
                            }
                        } catch (_: Throwable) {
                        } finally {
                            try { rec.stop() } catch (_: Throwable) {}
                            try { rec.release() } catch (_: Throwable) {}
                        }
                    } else {
                        rec.release()
                    }
                }
            } catch (_: Throwable) {}

            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                calibrateBtn.isEnabled = true
                calibrateBtn.alpha = 1f
                calibrateBtn.text = "测 3 秒环境音，自动设定灵敏度"
                if (samples == 0) {
                    Toast.makeText(this, "测量失败，请检查麦克风权限", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val avg = (sum / samples).toInt()
                val target = max(350, max(avg * 3, maxRms * 2 + 200))
                val sens = thresholdToSensitivity(target).coerceIn(20, 90)
                sensitivitySlider.setValue(sens.toFloat(), true)
                val th = sensitivityToThreshold(sens)
                Toast.makeText(this, "环境均值 $avg，已设为灵敏度 $sens（阈值 $th）", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun hasAudioPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissionsCompat() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        requestPermissions(list.toTypedArray(), 101)
    }

    private fun startRecorderService() {
        stopPlaybackInternal()
        startForegroundService(Intent(this, RecorderService::class.java))
        Toast.makeText(this, "开始监听，可直接熄屏", Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            if (hasAudioPermission()) startRecorderService()
            else Toast.makeText(this, "必须授予麦克风权限", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRecordings()
        handler.removeCallbacks(updater)
        handler.removeCallbacks(playerUpdater)
        handler.post(updater)
        handler.post(playerUpdater)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(updater)
        handler.removeCallbacks(playerUpdater)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopPlaybackInternal()
        super.onDestroy()
    }

    // ================= UI 辅助 =================
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun space(hDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp))
    }

    private fun roundedBg(
        fill: Int,
        radiusDp: Float,
        stroke: Int? = null,
        strokeDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            if (stroke != null) {
                setStroke(dp(strokeDp.toInt().coerceAtLeast(1)), stroke)
            }
        }
    }

    private fun makePageScroll(): ScrollView {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipToPadding = false
            setPadding(dp(16), dp(16), dp(16), dp(128))
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val linear = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
        }
        scroll.addView(linear)
        return scroll
    }

    private fun makeHeader(title: String, sub: String): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(12))
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 26f
            setTextColor(textMain)
            setTypeface(typeface, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = sub
            textSize = 11f
            setTextColor(accent)
            letterSpacing = 0.08f
            setPadding(0, dp(2), 0, 0)
        })
        return box
    }

    private fun makeGlassCard(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.argb(68, 255, 255, 255),
                    cardBg,
                    Color.argb(155, 16, 32, 48)
                )
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), cardStroke)
            }
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(10)
            }
        }
        glassCards.add(card)
        return card
    }

    private fun makeSectionTitle(t: String): TextView {
        return makeText(t, 15, accent).apply {
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
    }

    private fun makeText(t: String, sp: Int, color: Int): TextView {
        return TextView(this).apply {
            text = t
            textSize = sp.toFloat()
            setTextColor(color)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3)
                bottomMargin = dp(3)
            }
        }
    }

    private fun makePrimaryButton(text: String, bg: Int, fg: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 14f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fg)
            minWidth = 0
            minHeight = 0
            stateListAnimator = null
            background = if (Color.alpha(bg) >= 250) {
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(bg, blendColor(bg, Color.WHITE, 0.32f))
                ).apply {
                    cornerRadius = dp(17).toFloat()
                    setStroke(dp(1), Color.argb(130, 255, 255, 255))
                }
            } else {
                roundedBg(bg, 17f, Color.argb(120, 255, 255, 255), 1f)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSmallButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(textMain)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(150, 32, 62, 82), Color.argb(130, 18, 42, 58))
            ).apply {
                cornerRadius = dp(13).toFloat()
                setStroke(dp(1), Color.argb(110, 255, 255, 255))
            }
            stateListAnimator = null
            minWidth = 0
            minHeight = 0
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener { onClick() }
        }
    }

    private fun makeRowButton(text: String, onClick: () -> Unit): Button {
        return makeSmallButton(text, onClick).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        }
    }

    private fun makeGlassSlider(
        minVal: Float,
        maxVal: Float,
        init: Float,
        step: Float,
        onChange: (Int) -> Unit
    ): GlassSlider {
        return GlassSlider(this).apply {
            accentColor = this@MainActivity.accent
            configure(minVal, maxVal, init, step, onChange)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            )
        }
    }

    private fun fmtTime(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
    }

    private fun fmtDate(ms: Long): String {
        return SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
    }

    private fun fmtSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "${bytes} B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        }
    }

    companion object {
        private const val REQ_PICK_BG = 303

        fun sensitivityToThreshold(sens: Int): Int {
            val s = sens.coerceIn(0, 100)
            val factor = (100 - s) / 100.0
            return (12000.0 * factor * factor + 150.0).toInt()
        }

        fun thresholdToSensitivity(th: Int): Int {
            val normalized = ((th - 150.0) / 12000.0).coerceIn(0.0, 1.0)
            val factor = sqrt(normalized)
            return (100.0 - factor * 100.0).toInt().coerceIn(0, 100)
        }
    }
}

// ============================================================
// WAV 波形解析：从真实 PCM 数据提取分段峰值
// ============================================================
private object WavReader {

    private fun readFully(s: InputStream, buf: ByteArray, len: Int): Int {
        var off = 0
        while (off < len) {
            val n = s.read(buf, off, len - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    private fun le16(b: ByteArray, o: Int): Int {
        return (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    }

    private fun le32(b: ByteArray, o: Int): Int {
        return (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)
    }

    private fun tagEquals(b: ByteArray, o: Int, t: String): Boolean {
        if (o + 4 > b.size || t.length != 4) return false
        for (i in 0 until 4) {
            if (b[o + i].toInt().toChar() != t[i]) return false
        }
        return true
    }

    private fun skipBytes(s: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val sk = try { s.skip(left) } catch (_: Throwable) { 0L }
            if (sk > 0L) {
                left -= sk
            } else {
                if (s.read() < 0) return
                left -= 1L
            }
        }
    }

    fun readWaveform(ctx: Context, uri: Uri?, path: String?, bars: Int): FloatArray? {
        if (bars <= 0) return null
        var raw: InputStream? = null
        try {
            raw = when {
                uri != null -> ctx.contentResolver.openInputStream(uri)
                path != null -> FileInputStream(path)
                else -> null
            }
            val source = raw ?: return null
            val stream = BufferedInputStream(source, 32768)

            val head = ByteArray(12)
            if (readFully(stream, head, 12) < 12) return null
            if (!tagEquals(head, 0, "RIFF") || !tagEquals(head, 8, "WAVE")) return null

            var sampleRate = 16000
            var channels = 1
            var bits = 16
            var dataSize = 0L
            var foundData = false

            val chunk = ByteArray(8)
            var guard = 0
            while (guard < 64) {
                guard++
                if (readFully(stream, chunk, 8) < 8) break
                val id = String(chunk, 0, 4, Charsets.US_ASCII)
                val size = le32(chunk, 4).toLong() and 0xFFFFFFFFL
                when (id) {
                    "fmt " -> {
                        val n = size.toInt().coerceAtLeast(0)
                        val want = min(n, 64)
                        val fmt = ByteArray(want)
                        if (readFully(stream, fmt, want) < want) return null
                        if (n > want) skipBytes(stream, (n - want).toLong())
                        if (want >= 16) {
                            channels = le16(fmt, 2).coerceAtLeast(1)
                            sampleRate = le32(fmt, 4).coerceAtLeast(8000)
                            bits = le16(fmt, 14).coerceAtLeast(8)
                        }
                    }
                    "data" -> {
                        dataSize = size
                        foundData = true
                        break
                    }
                    else -> {
                        skipBytes(stream, size)
                    }
                }
            }

            if (!foundData) return null
            val bytesPerFrame = channels * (bits / 8)
            if (bits != 16 || bytesPerFrame <= 0) return null

            val totalFrames = (dataSize / bytesPerFrame).coerceAtLeast(1L)
            val maxFrames = sampleRate.toLong() * 180L
            val frames = min(totalFrames, maxFrames)
            val framesPerBar = (frames / bars).coerceAtLeast(1L)
            val samplesPerBar = framesPerBar * channels

            val peaks = FloatArray(bars)
            val buf = ByteArray(16384)
            var remaining = frames * bytesPerFrame
            var sampleIdx = 0L
            var barIdx = 0
            var barPeak = 0
            var maxPeak = 0

            loop@ while (remaining > 0L && barIdx < bars) {
                val want = min(buf.size.toLong(), remaining).toInt()
                if (readFully(stream, buf, want) < want) break
                remaining -= want.toLong()
                var o = 0
                while (o + 1 < want) {
                    val s = (buf[o].toInt() and 0xFF) or (buf[o + 1].toInt() shl 8)
                    val a = if (s < 0) -s else s
                    if (a > barPeak) barPeak = a
                    o += 2
                    sampleIdx++
                    if (sampleIdx >= samplesPerBar * (barIdx + 1L)) {
                        peaks[barIdx] = barPeak.toFloat()
                        if (barPeak > maxPeak) maxPeak = barPeak
                        barIdx++
                        barPeak = 0
                        if (barIdx >= bars) break@loop
                    }
                }
            }
            if (barIdx < bars) {
                peaks[barIdx.coerceIn(0, bars - 1)] = max(peaks[barIdx.coerceIn(0, bars - 1)], barPeak.toFloat())
                if (barPeak > maxPeak) maxPeak = barPeak
            }
            if (maxPeak <= 0) return null

            val out = FloatArray(bars)
            val maxF = maxPeak.toFloat()
            for (i in 0 until bars) {
                val r = sqrt((peaks[i] / maxF).coerceIn(0f, 1f))
                out[i] = (0.16f + 0.78f * r).coerceIn(0.14f, 0.95f)
            }
            return out
        } catch (_: Throwable) {
            return null
        } finally {
            try { raw?.close() } catch (_: Throwable) {}
        }
    }
}

// ============================================================
// 页面容器：只响应底部导航栏驱动的 progress，本身不抢手势
// ============================================================
class PageHost(context: Context) : FrameLayout(context) {

    private val pages = mutableListOf<View>()
    private var maxPos = 0
    private var pos = 0f

    fun addPage(v: View) {
        v.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        pages.add(v)
        addView(v)
        maxPos = (pages.size - 1).coerceAtLeast(0)
        applyPos()
    }

    fun setPosFromNav(p: Float) {
        val np = p.coerceIn(0f, maxPos.toFloat())
        if (abs(np - pos) < 0.00005f) return
        pos = np
        applyPos()
    }

    // 轻点导航按钮：立即切到目标页（不穿过中间页）
    fun snapTo(idx: Int) {
        pos = idx.coerceIn(0, maxPos).toFloat()
        applyPos()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyPos()
    }

    private fun applyPos() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val halfW = w * 0.5f
        val halfH = h * 0.5f
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val delta = i - pos
            val dist = abs(delta)
            v.pivotX = halfW
            v.pivotY = halfH
            v.translationX = delta * w
            if (dist < 1.02f) {
                val f = dist.coerceIn(0f, 1f)
                val sc = 1f - 0.045f * f
                v.scaleX = sc
                v.scaleY = sc
            } else {
                v.scaleX = 0.955f
                v.scaleY = 0.955f
            }
        }
    }
}

// ============================================================
// 液态玻璃底部导航栏（硬件加速 + 弹簧物理 + 果冻胶囊）
// ============================================================
class LiquidGlassNavBar(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")
    var onProgress: ((Float) -> Unit)? = null
    var onTabTap: ((Int) -> Unit)? = null
    var onSettle: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val sd = resources.displayMetrics.scaledDensity
    private fun fdp(v: Float) = v * d

    private val titles = arrayOf("监听", "录音", "设置", "外观")
    private val tabCount = 4

    // 交互状态
    private var progress = 0f
    private var velocity = 0f
    private var isDown = false
    private var isDragging = false
    private var downX = 0f
    private var downY = 0f
    private var downTab = 0
    private var dragStartProgress = 0f
    private var springing = false
    private var springTarget = 0f
    private var stretch = 0f
    private var press = 0f
    private var lastFrameNanos = 0L

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private val choreographer = Choreographer.getInstance()

    // 复用绘制对象
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val barRect = RectF()
    private val tmpRect = RectF()
    private val glossRect = RectF()
    private val bottomRect = RectF()
    private val innerStrokeRect = RectF()
    private val capRect = RectF()
    private val capGlossRect = RectF()
    private val iconRect = RectF()
    private val barPath = Path()
    private val starPath = Path()

    // 几何缓存
    private var geoW = 0
    private var geoH = 0
    private var barRadius = 0f
    private var innerLeft = 0f
    private var tabW = 0f
    private var centerY = 0f
    private var capBaseH = 0f
    private val tabCx = FloatArray(4)

    // Shader 缓存
    private var alphaFactor = 1f
    private var bodyShader: Shader? = null
    private var glossShader: Shader? = null
    private var bottomShader: Shader? = null
    private var borderShader: Shader? = null
    private var capShader: Shader? = null
    private var capGlossShader: Shader? = null
    private var glowShader: Shader? = null
    private var glowRadius = 0f

    // 弹簧参数（tabs 为单位）：ζ≈0.92，快速稳定、不来回抖
    private val springK = 300f
    private val springC = 32f
    private var springDrivesPages = false
    private var settledTab = 0
    private val glowMatrix = Matrix()

    init {
        isClickable = true
        buildStarPath()
    }

    fun setGlassAlpha(pct: Int) {
        val f = (pct / 100f).coerceIn(0.35f, 1f)
        if (abs(f - alphaFactor) < 0.002f) return
        alphaFactor = f
        rebuildShaders()
        invalidate()
    }

    private fun buildStarPath() {
        starPath.reset()
        val outer = 1f
        val inner = 0.36f
        for (k in 0..7) {
            val ang = Math.toRadians((k * 45 - 90).toDouble())
            val rad = if (k % 2 == 0) outer else inner
            val px = (cos(ang) * rad).toFloat()
            val py = (sin(ang) * rad).toFloat()
            if (k == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometry()
        rebuildShaders()
    }

    private fun geometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        geoW = width
        geoH = height

        barRect.set(fdp(10f), fdp(12f), w - fdp(10f), h - fdp(18f))
        barRadius = barRect.height() / 2f

        barPath.reset()
        barPath.addRoundRect(barRect, barRadius, barRadius, Path.Direction.CW)

        val innerPad = fdp(7f)
        innerLeft = barRect.left + innerPad
        tabW = ((barRect.right - innerPad) - innerLeft) / tabCount
        centerY = barRect.centerY()
        capBaseH = (barRect.height() - fdp(12f)).coerceAtLeast(1f)

        for (i in 0 until tabCount) {
            tabCx[i] = innerLeft + (i + 0.5f) * tabW
        }

        glowRadius = (tabW * 0.98f).coerceAtLeast(1f)

        glossRect.set(
            barRect.left + fdp(7f),
            barRect.top + fdp(1.5f),
            barRect.right - fdp(7f),
            barRect.top + barRect.height() * 0.50f
        )
        bottomRect.set(
            barRect.left + fdp(12f),
            barRect.bottom - barRect.height() * 0.40f,
            barRect.right - fdp(12f),
            barRect.bottom - fdp(1.5f)
        )
        textPaint.textSize = 10.5f * sd
    }

    private fun rebuildShaders() {
        if (geoW <= 0 || geoH <= 0 || tabW <= 0f) return
        val af = alphaFactor
        fun a(color: Int, alpha: Int): Int {
            val al = (alpha * af).toInt().coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (al shl 24)
        }

        bodyShader = LinearGradient(
            barRect.left, barRect.top, barRect.right, barRect.bottom,
            intArrayOf(
                a(Color.WHITE, 150),
                a(Color.rgb(140, 186, 226), 76),
                a(Color.rgb(24, 42, 62), 140),
                a(Color.rgb(6, 12, 20), 205)
            ),
            floatArrayOf(0f, 0.26f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )

        glossShader = LinearGradient(
            glossRect.left, glossRect.top, glossRect.left, glossRect.bottom,
            intArrayOf(
                a(Color.WHITE, 122),
                a(Color.WHITE, 32),
                a(Color.WHITE, 0)
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        bottomShader = LinearGradient(
            bottomRect.left, bottomRect.top, bottomRect.left, bottomRect.bottom,
            intArrayOf(
                a(Color.WHITE, 0),
                a(accentColor, 58)
            ),
            null,
            Shader.TileMode.CLAMP
        )

        borderShader = LinearGradient(
            barRect.left, barRect.top, barRect.right, barRect.bottom,
            intArrayOf(
                a(Color.WHITE, 238),
                a(Color.rgb(190, 225, 255), 122),
                a(Color.WHITE, 188)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        capShader = LinearGradient(
            0f, 0f, 0f, capBaseH,
            intArrayOf(
                a(Color.WHITE, 205),
                a(accentColor, 170),
                a(accentColor, 112),
                a(accentColor, 68)
            ),
            floatArrayOf(0f, 0.24f, 0.60f, 1f),
            Shader.TileMode.CLAMP
        )

        capGlossShader = LinearGradient(
            0f, 0f, 0f, capBaseH * 0.48f,
            intArrayOf(
                a(Color.WHITE, 140),
                a(Color.WHITE, 0)
            ),
            null,
            Shader.TileMode.CLAMP
        )

        glowShader = RadialGradient(
            0f, 0f, glowRadius,
            intArrayOf(
                a(accentColor, 118),
                a(accentColor, 42),
                a(accentColor, 0)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springing) return
            val dt = if (lastFrameNanos == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1000000000f).coerceIn(0.001f, 0.033f)
            }
            lastFrameNanos = frameTimeNanos

            val a = -springK * (progress - springTarget) - springC * velocity
            velocity += a * dt
            progress += velocity * dt

            val decay = 1f - exp(-dt * 14f)
            val targetStretch = (abs(velocity) / 20f).coerceIn(0f, 0.6f)
            stretch += (targetStretch - stretch) * decay
            press += (0f - press) * (1f - exp(-dt * 22f))

            if (abs(progress - springTarget) < 0.0015f && abs(velocity) < 0.03f) {
                progress = springTarget
                velocity = 0f
                stretch = 0f
                press = 0f
                springing = false
                lastFrameNanos = 0L
                val idx = round(progress).toInt().coerceIn(0, tabCount - 1)
                if (springDrivesPages) {
                    onProgress?.invoke(progress.coerceIn(0f, 3f))
                }
                if (idx != settledTab) {
                    settledTab = idx
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                invalidate()
                onSettle?.invoke(idx)
                return
            }

            if (springDrivesPages) {
                onProgress?.invoke(progress.coerceIn(0f, 3f))
            }
            invalidate()
            choreographer.postFrameCallback(this)
        }
    }

    private fun startSpring(target: Float, drivePages: Boolean) {
        springTarget = target.coerceIn(0f, 3f)
        springDrivesPages = drivePages
        springing = true
        lastFrameNanos = 0L
        choreographer.removeFrameCallback(frameCallback)
        choreographer.postFrameCallback(frameCallback)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tabW <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDown = true
                isDragging = false
                downX = event.x
                downY = event.y
                downTab = ((event.x - innerLeft) / tabW).toInt().coerceIn(0, tabCount - 1)
                dragStartProgress = progress.coerceIn(0f, 3f)
                velocity = 0f
                stretch = 0f
                press = 1f
                springing = false
                choreographer.removeFrameCallback(frameCallback)
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val vt = velocityTracker
                vt?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (!isDragging && abs(dx) > touchSlop && abs(dx) > abs(dy) * 0.8f) {
                    isDragging = true
                }
                if (isDragging) {
                    var target = dragStartProgress + dx / tabW
                    if (target < 0f) {
                        target *= 0.32f
                    } else if (target > 3f) {
                        target = 3f + (target - 3f) * 0.32f
                    }
                    progress = target
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    velocity = vx / tabW
                    stretch = (abs(velocity) / 16f).coerceIn(0f, 0.8f)
                    onProgress?.invoke(progress.coerceIn(0f, 3f))
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vt = velocityTracker
                vt?.addMovement(event)
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle()
                velocityTracker = null
                val tabsVel = vx / tabW
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL

                if (!isDragging) {
                    // 轻点：页面立即切到目标页，胶囊单独飞过去，不穿中间页
                    val target = downTab.coerceIn(0, tabCount - 1)
                    velocity = 0f
                    isDown = false
                    stretch = 0f
                    onTabTap?.invoke(target)
                    startSpring(target.toFloat(), false)
                    return true
                }

                // 拖动松手：按位置 + 速度选目标页，页面跟着胶囊一起弹回，最多吸附相邻页
                val cur = progress.coerceIn(0f, 3f)
                var target: Int = when {
                    cancelled -> round(cur).toInt()
                    abs(tabsVel) > 5f -> if (tabsVel > 0f) ceil(cur).toInt() else floor(cur).toInt()
                    else -> round(cur + tabsVel * 0.14f).toInt()
                }
                val lo = floor(cur).toInt().coerceIn(0, tabCount - 1)
                val hi = ceil(cur).toInt().coerceIn(0, tabCount - 1)
                if (target < lo) target = lo
                if (target > hi) target = hi
                target = target.coerceIn(0, tabCount - 1)

                velocity = tabsVel.coerceIn(-8f, 8f)
                isDown = false
                isDragging = false
                startSpring(target.toFloat(), true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun drawSoftShadow(canvas: Canvas) {
        // 用多层扩散圆角矩形模拟悬浮阴影（硬件加速下比 setShadowLayer 快得多）
        fillPaint.shader = null
        for (i in 4 downTo 1) {
            val spread = fdp(1.7f) * i
            val dy = fdp(1.6f) + fdp(0.9f) * i
            tmpRect.set(
                barRect.left - spread,
                barRect.top - spread + dy,
                barRect.right + spread,
                barRect.bottom + spread + dy
            )
            fillPaint.color = Color.argb(9 + 5 * (4 - i), 0, 0, 0)
            canvas.drawRoundRect(tmpRect, barRadius + spread, barRadius + spread, fillPaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (geoW != width || geoH != height) {
            geometry()
            rebuildShaders()
        }
        if (tabW <= 0f || bodyShader == null) return

        val p = progress.coerceIn(0f, 3f)
        val activeCx = innerLeft + (p + 0.5f) * tabW
        val cappedCx = activeCx.coerceIn(innerLeft + tabW * 0.5f, innerLeft + tabW * 3.5f)

        drawSoftShadow(canvas)

        // 1. 玻璃主体
        fillPaint.shader = bodyShader
        canvas.drawRoundRect(barRect, barRadius, barRadius, fillPaint)
        fillPaint.shader = null

        // 2. 选中位置的折射散射光（平移 Shader 本地矩阵后画底板，避免每帧 clipPath）
        val gs = glowShader
        if (gs != null) {
            glowMatrix.setTranslate(cappedCx, centerY)
            gs.setLocalMatrix(glowMatrix)
            fillPaint.shader = gs
            canvas.drawRoundRect(barRect, barRadius, barRadius, fillPaint)
            fillPaint.shader = null
        }

        // 3. 顶部镜面高光弧
        fillPaint.shader = glossShader
        canvas.drawRoundRect(glossRect, glossRect.height() / 2f, glossRect.height() / 2f, fillPaint)
        fillPaint.shader = null

        // 4. 底部环境反光
        fillPaint.shader = bottomShader
        canvas.drawRoundRect(bottomRect, bottomRect.height() / 2f, bottomRect.height() / 2f, fillPaint)
        fillPaint.shader = null

        // 5. 外描边（渐变玻璃边）
        strokePaint.shader = borderShader
        strokePaint.strokeWidth = fdp(1.4f)
        canvas.drawRoundRect(barRect, barRadius, barRadius, strokePaint)
        strokePaint.shader = null

        // 6. 内高光白描边
        val ip = fdp(2.2f)
        innerStrokeRect.set(
            barRect.left + ip,
            barRect.top + ip,
            barRect.right - ip,
            barRect.bottom - ip
        )
        strokePaint.strokeWidth = fdp(0.9f)
        strokePaint.color = Color.argb((72 * alphaFactor).toInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawRoundRect(innerStrokeRect, barRadius - ip, barRadius - ip, strokePaint)

        // 7. 液态胶囊
        val frac = p - floor(p)
        val mid = sin((frac * Math.PI).toFloat()).coerceIn(0f, 1f)
        val baseW = (tabW - fdp(8f)).coerceAtLeast(1f)
        val sx = 1f + 0.13f * stretch + 0.045f * mid
        val sy = (1f - 0.10f * stretch) * (1f + 0.02f * mid) * (1f - 0.02f * press)
        val capW = (baseW * sx).coerceAtMost(tabW + fdp(10f))
        val capH = (capBaseH * sy).coerceAtLeast(1f)
        val cx = cappedCx
        val cy = centerY

        // 胶囊外围柔光
        fillPaint.shader = null
        val grow1 = fdp(5f) + 3f * stretch
        fillPaint.color = withAlpha(accentColor, (30 * alphaFactor).toInt().coerceIn(0, 255))
        tmpRect.set(cx - capW / 2f - grow1, cy - capH / 2f - grow1, cx + capW / 2f + grow1, cy + capH / 2f + grow1)
        canvas.drawRoundRect(tmpRect, capH / 2f + grow1, capH / 2f + grow1, fillPaint)
        val grow2 = fdp(2.2f) + 1.4f * stretch
        fillPaint.color = withAlpha(accentColor, (52 * alphaFactor).toInt().coerceIn(0, 255))
        tmpRect.set(cx - capW / 2f - grow2, cy - capH / 2f - grow2, cx + capW / 2f + grow2, cy + capH / 2f + grow2)
        canvas.drawRoundRect(tmpRect, capH / 2f + grow2, capH / 2f + grow2, fillPaint)

        // 胶囊主体（局部坐标绘制，内部渐变随高度自适应拉伸）
        capRect.set(cx - capW / 2f, cy - capH / 2f, cx + capW / 2f, cy + capH / 2f)
        val cRad = capH / 2f
        canvas.save()
        canvas.translate(capRect.left, capRect.top)
        fillPaint.shader = capShader
        canvas.drawRoundRect(0f, 0f, capW, capH, cRad, cRad, fillPaint)
        fillPaint.shader = capGlossShader
        capGlossRect.set(fdp(4f), fdp(1.5f), capW - fdp(4f), capH * 0.48f)
        canvas.drawRoundRect(capGlossRect, capGlossRect.height() / 2f, capGlossRect.height() / 2f, fillPaint)
        fillPaint.shader = null
        canvas.restore()

        // 胶囊高亮描边
        strokePaint.color = Color.argb((225 * alphaFactor).toInt().coerceIn(0, 255), 255, 255, 255)
        strokePaint.strokeWidth = fdp(1.15f)
        canvas.drawRoundRect(capRect, cRad, cRad, strokePaint)

        // 8. 图标与文字
        val iconY = barRect.top + barRect.height() * 0.37f
        val labelY = barRect.bottom - fdp(11f)
        for (i in 0 until tabCount) {
            val focus = (1f - abs(p - i)).coerceIn(0f, 1f)
            val col = blendColor(Color.argb(190, 208, 224, 242), Color.WHITE, focus)
            val cxx = tabCx[i]
            val scale = 1f + 0.07f * focus
            drawIcon(canvas, i, cxx, iconY - fdp(1.2f) * focus, col, scale)
            textPaint.color = col
            canvas.drawText(titles[i], cxx, labelY, textPaint)
        }
    }

    private fun drawIcon(c: Canvas, idx: Int, cx: Float, cy: Float, color: Int, s: Float) {
        iconPaint.color = color
        when (idx) {
            0 -> {
                // 麦克风
                iconPaint.style = Paint.Style.STROKE
                iconPaint.strokeWidth = fdp(1.65f) * s
                val hw = fdp(2.8f) * s
                iconRect.set(cx - hw, cy - fdp(6.6f) * s, cx + hw, cy + fdp(1.6f) * s)
                c.drawRoundRect(iconRect, hw, hw, iconPaint)
                c.drawArc(
                    cx - fdp(5.3f) * s, cy - fdp(2.6f) * s,
                    cx + fdp(5.3f) * s, cy + fdp(3.4f) * s,
                    0f, 180f, false, iconPaint
                )
                c.drawLine(cx, cy + fdp(3.4f) * s, cx, cy + fdp(5.8f) * s, iconPaint)
            }
            1 -> {
                // 声波（零分配）
                iconPaint.style = Paint.Style.FILL
                val gap = fdp(2.9f) * s
                val bw = fdp(1.25f) * s
                for (k in -2..2) {
                    val base = when (abs(k)) {
                        0 -> fdp(11.0f)
                        1 -> fdp(7.6f)
                        else -> fdp(4.4f)
                    }
                    val hh = base * s
                    val x = cx + k * gap
                    iconRect.set(x - bw, cy - hh / 2f, x + bw, cy + hh / 2f)
                    c.drawRoundRect(iconRect, bw, bw, iconPaint)
                }
            }
            2 -> {
                // 滑杆（零分配）
                val half = fdp(5.6f) * s
                val step = fdp(4.4f) * s
                val knobR = fdp(1.85f) * s
                iconPaint.strokeWidth = fdp(1.55f) * s
                iconPaint.style = Paint.Style.STROKE
                c.drawLine(cx - half, cy - step, cx + half, cy - step, iconPaint)
                c.drawLine(cx - half, cy, cx + half, cy, iconPaint)
                c.drawLine(cx - half, cy + step, cx + half, cy + step, iconPaint)
                iconPaint.style = Paint.Style.FILL
                c.drawCircle(cx - fdp(1.8f) * s, cy - step, knobR, iconPaint)
                c.drawCircle(cx + fdp(2.1f) * s, cy, knobR, iconPaint)
                c.drawCircle(cx - fdp(0.6f) * s, cy + step, knobR, iconPaint)
            }
            3 -> {
                // 四角星
                iconPaint.style = Paint.Style.FILL
                c.save()
                c.translate(cx, cy)
                c.scale(fdp(6.8f) * s, fdp(6.8f) * s)
                c.drawPath(starPath, iconPaint)
                c.restore()
            }
        }
    }

    override fun onDetachedFromWindow() {
        springing = false
        choreographer.removeFrameCallback(frameCallback)
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}

// ============================================================
// 实时发光声波
// ============================================================
class LiveWaveformView(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")
    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d

    private val levels = FloatArray(40) { 0.08f }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barRect = RectF()
    private var shader: Shader? = null

    fun push(norm: Float) {
        val n = levels.size
        for (i in 0 until n - 1) levels[i] = levels[i + 1]
        levels[n - 1] = norm.coerceIn(0.06f, 1f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shader = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val sh = shader ?: LinearGradient(
            0f, 0f, w, 0f,
            intArrayOf(accentColor, Color.parseColor("#A78BFA"), accentColor),
            null,
            Shader.TileMode.CLAMP
        ).also { shader = it }

        paint.shader = sh
        paint.color = accentColor

        val n = levels.size
        val gap = fdp(3f)
        val bw = (w - gap * (n - 1)) / n
        val cy = h / 2f
        val radius = bw / 2f

        for (i in 0 until n) {
            val bh = max(fdp(4f), levels[i] * h * 0.88f)
            val left = i * (bw + gap)
            barRect.set(left, cy - bh / 2f, left + bw, cy + bh / 2f)
            canvas.drawRoundRect(barRect, radius, radius, paint)
        }
        paint.shader = null
    }
}

// ============================================================
// 可拖动波形进度条（支持真实 WAV 波形）
// ============================================================
class WaveformScrubView(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")
    var onSeekStart: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var onSeekEnd: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d
    private val bars = 64
    private var heights = FloatArray(bars)
    private var progress = 0f
    private var seed = 42
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barRect = RectF()

    init {
        buildHeights()
    }

    fun setSeed(s: Int) {
        seed = s
        buildHeights()
        invalidate()
    }

    // 真实波形：把任意长度的峰值数组重采样到 bars 根柱
    fun setWave(amps: FloatArray) {
        val n = amps.size
        if (n <= 0) return
        val dst = FloatArray(bars)
        for (i in 0 until bars) {
            val idx = ((i * n) / bars).coerceIn(0, n - 1)
            dst[i] = amps[idx].coerceIn(0.14f, 0.96f)
        }
        heights = dst
        invalidate()
    }

    fun setProgress(p: Float) {
        val np = p.coerceIn(0f, 1f)
        if (abs(np - progress) < 0.0002f) return
        progress = np
        invalidate()
    }

    private fun buildHeights() {
        var r = seed
        for (i in 0 until bars) {
            r = (r * 1103515245 + 12345) and 0x7fffffff
            val rand = (r % 100) / 100f
            val env = sin(i * 0.18f) * 0.35f + 0.65f
            heights[i] = (0.16f + 0.64f * env * (0.4f + 0.6f * rand)).coerceIn(0.15f, 0.95f)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                onSeekStart?.invoke()
                updateFromX(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromX(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onSeekEnd?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromX(x: Float) {
        val w = width.toFloat()
        if (w <= 0f) return
        progress = (x / w).coerceIn(0f, 1f)
        onSeek?.invoke(progress)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = fdp(2.2f)
        val bw = (w - gap * (bars - 1)) / bars
        val cy = h * 0.50f
        val radius = bw / 2f
        val activeIndex = (progress * bars).toInt().coerceIn(0, bars)

        for (i in 0 until bars) {
            val bh = max(fdp(5f), heights[i] * h * 0.86f)
            val left = i * (bw + gap)
            barRect.set(left, cy - bh / 2f, left + bw, cy + bh / 2f)
            paint.color = if (i < activeIndex) accentColor else Color.argb(105, 190, 210, 230)
            canvas.drawRoundRect(barRect, radius, radius, paint)
        }

        val px = (w * progress).coerceIn(fdp(1.2f), w - fdp(1.2f))
        // 播放头柔光
        paint.color = withAlpha(accentColor, 70)
        canvas.drawCircle(px, cy, fdp(13f), paint)
        paint.color = Color.WHITE
        canvas.drawRoundRect(px - fdp(1.2f), h * 0.10f, px + fdp(1.2f), h * 0.90f, fdp(2f), fdp(2f), paint)
        canvas.drawCircle(px, cy, fdp(6.5f), paint)
        paint.color = accentColor
        canvas.drawCircle(px, cy, fdp(2.8f), paint)
    }
}

// ============================================================
// 自定义发光玻璃滑块
// ============================================================
class GlassSlider(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")
    private var minVal = 0f
    private var maxVal = 100f
    private var step = 1f
    private var value = 0f
    private var onChange: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()
    private val fillRect = RectF()
    private var fillShader: LinearGradient? = null
    private var fillShaderWidth = -1f

    fun configure(min: Float, max: Float, init: Float, stepVal: Float, callback: (Int) -> Unit) {
        minVal = min
        maxVal = max
        step = stepVal
        value = init.coerceIn(minVal, maxVal)
        onChange = callback
        invalidate()
    }

    fun intValue(): Int = round(value).toInt()

    fun setValue(v: Float, notify: Boolean = false) {
        val nv = v.coerceIn(minVal, maxVal)
        value = nv
        invalidate()
        if (notify) onChange?.invoke(intValue())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, fdp(44f).toInt())
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val pad = fdp(16f)
                val usable = (width - pad * 2f).coerceAtLeast(1f)
                val frac = ((event.x - pad) / usable).coerceIn(0f, 1f)
                val raw = minVal + frac * (maxVal - minVal)
                val snapped = if (step > 0f) round(raw / step) * step else raw
                val newVal = snapped.coerceIn(minVal, maxVal)
                if (newVal != value) {
                    value = newVal
                    invalidate()
                    onChange?.invoke(intValue())
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cy = h / 2f
        val pad = fdp(16f)
        val frac = if (maxVal > minVal) (value - minVal) / (maxVal - minVal) else 0f

        trackRect.set(pad, cy - fdp(3.5f), w - pad, cy + fdp(3.5f))
        paint.shader = null
        paint.color = Color.parseColor("#44556677")
        canvas.drawRoundRect(trackRect, fdp(4f), fdp(4f), paint)

        val thumbX = pad + (w - pad * 2f) * frac
        if (thumbX > pad) {
            fillRect.set(pad, cy - fdp(3.5f), thumbX, cy + fdp(3.5f))
            val span = (w - pad * 2f).coerceAtLeast(1f)
            if (fillShader == null || fillShaderWidth != span) {
                fillShaderWidth = span
                fillShader = LinearGradient(
                    0f, cy, span, cy,
                    intArrayOf(withAlpha(accentColor, 140), accentColor),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.save()
            canvas.translate(pad, 0f)
            paint.shader = fillShader
            canvas.drawRoundRect(0f, fillRect.top, thumbX - pad, fillRect.bottom, fdp(4f), fdp(4f), paint)
            paint.shader = null
            canvas.restore()
        }

        // 滑块柔光
        paint.color = withAlpha(accentColor, 60)
        canvas.drawCircle(thumbX, cy, fdp(14f), paint)
        paint.color = accentColor
        canvas.drawCircle(thumbX, cy, fdp(9f), paint)
        paint.color = Color.WHITE
        canvas.drawCircle(thumbX, cy, fdp(7.4f), paint)
        paint.color = accentColor
        canvas.drawCircle(thumbX, cy, fdp(3.2f), paint)
    }
}
