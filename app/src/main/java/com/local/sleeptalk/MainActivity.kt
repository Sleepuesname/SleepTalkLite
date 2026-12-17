package com.local.sleeptalk

import android.Manifest
import android.animation.Animator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

private fun withAlpha(color: Int, alpha: Int): Int {
    return (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}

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

    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView
    private lateinit var playerScrub: WaveformScrubView
    private lateinit var playPauseBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var autoNextBtn: Button
    private lateinit var listStatsText: TextView
    private lateinit var filterFavBtn: Button
    private lateinit var recordingsContainer: LinearLayout

    private lateinit var sensitivityValueText: TextView
    private lateinit var sensitivitySlider: GlassSlider
    private lateinit var thresholdText: TextView
    private lateinit var calibrateBtn: Button
    private lateinit var filterSwitch: Switch

    private lateinit var bgStatusText: TextView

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
            val rms = RecorderService.currentRms
            val running = RecorderService.isRunning
            val count = RecorderService.recordCount

            if (running) {
                val elapsed = SystemClock.elapsedRealtime() - RecorderService.listeningStartMs
                statusPill.text = "● 监听中"
                statusPill.setTextColor(green)
                statusPill.background = roundedBg(withAlpha(green, 45), 20f, green, 1f)
                statusDetail.text = "已监听 ${fmtTime(elapsed)} · 本次保存 $count 段"
                startBtn.isEnabled = false
                startBtn.alpha = 0.45f
                stopBtn.isEnabled = true
                stopBtn.alpha = 1f
            } else {
                statusPill.text = "○ 未监听"
                statusPill.setTextColor(textSub)
                statusPill.background = roundedBg(Color.argb(70, 27, 51, 66), 20f, cardStroke, 1f)
                statusDetail.text = "点「开始监听」后可直接熄屏"
                startBtn.isEnabled = true
                startBtn.alpha = 1f
                stopBtn.isEnabled = false
                stopBtn.alpha = 0.45f
            }

            val threshold = sensitivityToThreshold(sensitivitySlider.intValue()).coerceAtLeast(1)
            val ratio = (rms.toFloat() / threshold.toFloat()).coerceIn(0f, 1f)
            liveWave.push(ratio)
            volumeText.text = "实时音量 RMS $rms   ·   触发阈值 $threshold"

            val holdMin = prefs.getInt("holdoff", 0)
            val silSec = prefs.getInt("silence", 4)
            val maxSec = prefs.getInt("max_clip_sec", 30)
            val autoH = prefs.getInt("auto_stop_hours", 0)
            val filterOn = if (prefs.getBoolean("filter", true)) "开启" else "关闭"

            statCountText.text = "本次\n$count 段"
            statSensText.text = "灵敏度\n${sensitivitySlider.intValue()}"
            statSilenceText.text = "静音截止\n${silSec}秒"

            homeSummaryText.text =
                "启动延迟 ${holdMin} 分钟   ·   单段最长 ${maxSec} 秒\n" +
                "自动停止 ${if (autoH == 0) "关闭" else "${autoH} 小时"}   ·   杂音过滤 $filterOn"

            if (count != lastKnownCount) {
                lastKnownCount = count
                if (count > 0) refreshRecordings()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        accent = prefs.getInt("accent_color", accentPresets[0])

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
                dp(74)
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(18), 0, dp(18), dp(16))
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

        pageHost.onProgressChanged = { p ->
            navBar.setProgressFromPager(p)
        }
        pageHost.onPageSettled = { idx ->
            navBar.finishSettle(idx)
        }

        navBar.onDragProgress = { p ->
            pageHost.setPosFromNav(p)
        }
        navBar.onRequestSettle = { idx ->
            pageHost.animateToPage(idx)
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

    private fun buildListenPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("监听中心", "DREAMVOICE STUDIO · 智能声控分段录制"))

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
                "• 按住底部玻璃栏左右拖动，页面与胶囊实时跟手\n" +
                "• 页面本身上下滚动，不再全屏左右误切\n" +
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
            background = roundedBg(Color.argb(120, 18, 40, 56), 18f, cardStroke, 1f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
        }
        parent.addView(tv)
        return tv
    }

    private fun buildRecordingsPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("录音工坊", "WAVEFORM PLAYER · 手势波形拖动"))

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
                dp(84)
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
        row1.addView(makeSmallButton("−5秒") { seekRelative(-5000) })
        playPauseBtn = makeSmallButton("▶ 播放") { togglePlayPause() }
        row1.addView(playPauseBtn)
        row1.addView(makeSmallButton("+5秒") { seekRelative(5000) })
        row1.addView(makeSmallButton("停止") {
            stopPlaybackInternal()
            renderList()
        })
        playerCard.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        speedBtn = makeSmallButton("倍速 1.0x") {
            playbackSpeed = when (playbackSpeed) {
                1.0f -> 1.5f
                1.5f -> 2.0f
                else -> 1.0f
            }
            speedBtn.text = "倍速 ${playbackSpeed}x"
            if (isPlaying) player?.let { applySpeed(it) }
        }
        row2.addView(speedBtn)
        autoNextBtn = makeSmallButton("自动连播：开") {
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
        filterFavBtn = makeSmallButton("显示：全部") {
            showFavoritesOnly = !showFavoritesOnly
            filterFavBtn.text = if (showFavoritesOnly) "显示：仅收藏" else "显示：全部"
            renderList()
        }
        ctrlRow.addView(filterFavBtn)
        ctrlRow.addView(makeSmallButton("刷新列表") {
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

    private fun buildSettingsPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("参数调校", "PRECISION AUDIO ENGINE"))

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
        sensCard.addView(space(6))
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

    private fun buildAppearancePage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("外观工坊", "LIQUID GLASS · 个性化主题"))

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
        pickRow.addView(makeSmallButton("从相册选择图片") { pickBackgroundImage() })
        pickRow.addView(makeSmallButton("恢复默认背景") { clearBackgroundImage() })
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
        val glassLabel = makeText("玻璃透明度：$glassVal%", 13, textMain)
        glassCard.addView(glassLabel)
        glassCard.addView(makeGlassSlider(35f, 100f, glassVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("glass_alpha", v).apply()
            glassLabel.text = "玻璃透明度：$v%"
            applyGlassOpacity(v)
        })

        glassCard.addView(space(8))
        glassCard.addView(
            makeText(
                "底部导航为 iOS 26 风格液态玻璃：\n" +
                "• 轻点按钮可切换页面\n" +
                "• 按住左右拖动，胶囊拉伸且页面实时跟手\n" +
                "• 松手自动吸附到最近一页",
                12,
                textSub
            )
        )
        root.addView(glassCard)

        return scroll
    }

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
        val f = getBgFile()
        if (f.exists()) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, opts)
            var sample = 1
            while (opts.outWidth / sample > 1920 || opts.outHeight / sample > 1920) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(f.absolutePath, decodeOpts)
            if (bmp != null) {
                bgImage.setImageBitmap(bmp)
                bgImage.visibility = View.VISIBLE
                if (::bgStatusText.isInitialized) bgStatusText.text = "当前：自定义相册图片"
            } else {
                bgImage.setImageDrawable(null)
                bgImage.visibility = View.GONE
                if (::bgStatusText.isInitialized) bgStatusText.text = "当前：默认深色渐变"
            }
        } else {
            bgImage.setImageDrawable(null)
            bgImage.visibility = View.GONE
            if (::bgStatusText.isInitialized) bgStatusText.text = "当前：默认深色渐变"
        }
        applyBackgroundSettings()
    }

    private fun applyBackgroundSettings() {
        val hasImage = bgImage.visibility == View.VISIBLE
        val dimPct = prefs.getInt("bg_dim", 45)

        if (hasImage) {
            val alpha = (dimPct * 255 / 100).coerceIn(0, 235)
            bgDim.setBackgroundColor(Color.argb(alpha, 4, 10, 18))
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
        val navBg = navBar.background?.mutate()
        if (navBg != null) {
            navBg.alpha = alphaVal
            navBar.background = navBg
        }
        navBar.setGlassAlpha(pct)
    }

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
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)

                while (cursor.moveToNext() && items.size < 200) {
                    val id = cursor.getLong(idIdx)
                    val name = cursor.getString(nameIdx) ?: "sleep_$id.wav"
                    val dateMs = cursor.getLong(dateIdx) * 1000L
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
                background = roundedBg(Color.argb(140, 16, 36, 50), 16f, Color.argb(90, 255, 255, 255), 1f)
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
            row.addView(makeSmallButton(if (isCurrent && isPlaying) "⏸ 暂停" else "▶ 播放") {
                playItem(item)
            })
            row.addView(makeSmallButton(if (item.isFavorite) "★ 已收藏" else "☆ 收藏") {
                toggleFavorite(item)
            })
            row.addView(makeSmallButton("分享") {
                shareItem(item)
            })
            row.addView(makeSmallButton("删除") {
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
            p = MediaPlayer()
            when {
                item.uri != null -> p.setDataSource(this, item.uri)
                item.path != null -> p.setDataSource(item.path)
                else -> {
                    p.release()
                    return
                }
            }
            p.prepare()
            p.setOnCompletionListener {
                handler.post {
                    if (autoNext) playNext() else {
                        stopPlaybackInternal()
                        renderList()
                    }
                }
            }
            player = p
            currentItem = item
            isPrepared = true
            isPlaying = true
            applySpeed(p)
            p.start()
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

    private fun loadWaveform(item: AudioItem) {
        Thread {
            try {
                var input: InputStream? = null
                if (item.uri != null) {
                    input = contentResolver.openInputStream(item.uri)
                } else if (item.path != null) {
                    input = FileInputStream(item.path)
                }
                if (input == null) return@Thread

                input.use { stream ->
                    val allBytes = stream.readBytes()
                    if (allBytes.size <= 44) return@Thread
                    val dataStart = 44
                    val pcmLen = allBytes.size - dataStart
                    val totalSamples = pcmLen / 2
                    if (totalSamples < 56) return@Thread

                    val bars = 56
                    val raw = FloatArray(bars)
                    var maxAmp = 1f
                    val chunk = totalSamples / bars

                    for (b in 0 until bars) {
                        val start = dataStart + b * chunk * 2
                        val end = (start + chunk * 2).coerceAtMost(allBytes.size)
                        var sum = 0.0
                        var count = 0
                        var i = start
                        while (i + 1 < end) {
                            val lo = allBytes[i].toInt() and 0xFF
                            val hi = allBytes[i + 1].toInt()
                            val sample = (hi shl 8) or lo
                            sum += abs(sample).toDouble()
                            count++
                            i += 2
                        }
                        val avg = if (count > 0) (sum / count).toFloat() else 0f
                        raw[b] = avg
                        if (avg > maxAmp) maxAmp = avg
                    }

                    val norm = FloatArray(bars) { idx ->
                        val v = raw[idx] / maxAmp
                        (0.15f + 0.80f * sqrt(v.coerceIn(0f, 1f))).coerceIn(0.15f, 0.95f)
                    }

                    runOnUiThread {
                        if (currentItem?.key == item.key) {
                            playerScrub.setHeights(norm)
                        }
                    }
                }
            } catch (_: Throwable) {}
        }.start()
    }

    private fun playNext() {
        val list = displayedItems.ifEmpty { allItems }
        val curKey = currentItem?.key
        val idx = list.indexOfFirst { it.key == curKey }
        val next = if (idx >= 0 && idx + 1 < list.size) list[idx + 1] else null
        if (next != null) playItem(next) else {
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
        playPauseBtn.text = "▶ 播放"
        playerTitle.text = "未选择录音"
        playerTime.text = "00:00 / 00:00"
        playerScrub.setProgress(0f)
    }

    private fun toggleFavorite(item: AudioItem) {
        val set = (prefs.getStringSet("favorites", emptySet()) ?: emptySet()).toMutableSet()
        if (set.contains(item.key)) set.remove(item.key) else set.add(item.key)
        prefs.edit().putStringSet("favorites", set).apply()
        refreshRecordings()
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
            if (item.uri != null) contentResolver.delete(item.uri, null, null)
            else if (item.path != null) File(item.path).delete()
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

    private fun calibrateEnvironment() {
        if (!hasAudioPermission()) {
            requestPermissionsCompat()
            return
        }
        calibrateBtn.isEnabled = false
        calibrateBtn.text = "正在测 3 秒环境音，请保持安静..."
        Thread {
            var sum = 0.0
            var maxRms = 0
            var samples = 0

            if (RecorderService.isRunning) {
                val end = SystemClock.elapsedRealtime() + 3000
                while (SystemClock.elapsedRealtime() < end) {
                    val r = RecorderService.currentRms
                    sum += r
                    if (r > maxRms) maxRms = r
                    samples++
                    try { Thread.sleep(100) } catch (_: Throwable) {}
                }
            } else {
                val sampleRate = 16000
                val frame = 1024
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val rec = try {
                    AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        max(minBuf, frame * 8)
                    )
                } catch (_: Throwable) {
                    null
                }

                if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording()
                    val buf = ShortArray(frame)
                    val end = SystemClock.elapsedRealtime() + 3000
                    while (SystemClock.elapsedRealtime() < end) {
                        val n = rec.read(buf, 0, frame)
                        if (n > 0) {
                            var sq = 0.0
                            for (i in 0 until n) {
                                val s = buf[i].toInt()
                                sq += (s * s).toDouble()
                            }
                            val rms = sqrt(sq / n).toInt()
                            sum += rms
                            if (rms > maxRms) maxRms = rms
                            samples++
                        }
                    }
                    try { rec.stop() } catch (_: Throwable) {}
                    rec.release()
                } else {
                    rec?.release()
                }
            }

            runOnUiThread {
                calibrateBtn.isEnabled = true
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
        handler.post(updater)
        handler.post(playerUpdater)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(updater)
        handler.removeCallbacks(playerUpdater)
    }

    override fun onDestroy() {
        stopPlaybackInternal()
        super.onDestroy()
    }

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
            setPadding(dp(16), dp(16), dp(16), dp(108))
            isVerticalScrollBarEnabled = false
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
            background = roundedBg(bg, 16f, Color.argb(120, 255, 255, 255), 1f)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }
    }

    private fun makeSmallButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(textMain)
            background = roundedBg(Color.argb(130, 24, 52, 68), 13f, Color.argb(110, 255, 255, 255), 1f)
            stateListAnimator = null
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
            setOnClickListener { onClick() }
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

class PageHost(context: Context) : FrameLayout(context) {

    private val pages = mutableListOf<View>()
    private var currentPos = 0f
    private var maxPos = 0
    private var animator: ValueAnimator? = null

    var onProgressChanged: ((Float) -> Unit)? = null
    var onPageSettled: ((Int) -> Unit)? = null

    fun addPage(v: View) {
        v.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        pages.add(v)
        addView(v)
        maxPos = (pages.size - 1).coerceAtLeast(0)
        applyPos(currentPos)
    }

    fun setPosFromNav(p: Float) {
        cancelAnim()
        currentPos = p.coerceIn(0f, maxPos.toFloat())
        applyPos(currentPos)
        onProgressChanged?.invoke(currentPos)
    }

    fun animateToPage(target: Int) {
        val t = target.coerceIn(0, maxPos)
        val end = t.toFloat()
        val start = currentPos
        cancelAnim()

        if (abs(end - start) < 0.002f) {
            currentPos = end
            applyPos(end)
            onProgressChanged?.invoke(end)
            onPageSettled?.invoke(t)
            return
        }

        val anim = ValueAnimator.ofFloat(start, end)
        val dist = abs(end - start)
        anim.duration = (240f * dist.coerceIn(0.35f, 1f)).toLong().coerceAtLeast(110L)
        anim.interpolator = DecelerateInterpolator(1.85f)
        anim.addUpdateListener {
            currentPos = it.animatedValue as Float
            applyPos(currentPos)
            onProgressChanged?.invoke(currentPos.coerceIn(0f, maxPos.toFloat()))
        }
        anim.addListener(object : Animator.AnimatorListener {
            override fun onAnimationStart(a: Animator) {}
            override fun onAnimationEnd(a: Animator) {
                currentPos = end
                applyPos(end)
                onProgressChanged?.invoke(end)
                onPageSettled?.invoke(t)
            }
            override fun onAnimationCancel(a: Animator) {}
            override fun onAnimationRepeat(a: Animator) {}
        })
        animator = anim
        anim.start()
    }

    private fun cancelAnim() {
        try { animator?.cancel() } catch (_: Throwable) {}
        animator = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyPos(currentPos)
    }

    private fun applyPos(pos: Float) {
        if (width <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val delta = i - pos
            val dist = abs(delta)
            v.translationX = delta * w
            v.pivotX = w / 2f
            v.pivotY = h / 2f

            if (dist <= 1.05f) {
                v.visibility = View.VISIBLE
                val f = dist.coerceIn(0f, 1f)
                v.alpha = 1f - 0.32f * f
                val sc = 1f - 0.045f * f
                v.scaleX = sc
                v.scaleY = sc
            } else {
                v.visibility = View.INVISIBLE
            }
        }
    }
}

class LiquidGlassNavBar(context: Context) : View(context) {

    var accentColor = Color.parseColor("#38BDF8")
    var onDragProgress: ((Float) -> Unit)? = null
    var onRequestSettle: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d

    private var progress = 0f
    private var isInteracting = false
    private var isDragging = false
    private var downX = 0f
    private var downY = 0f
    private var downTab = 0
    private var startProgress = 0f
    private var dragStretch = 0f
    private var pressGlow = 0f

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null

    private val titles = arrayOf("监听", "录音", "设置", "外观")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val insetRect = RectF()
    private val capsule = RectF()
    private val glossRect = RectF()
    private val clipPath = Path()
    private val iconPath = Path()

    private var glassAlphaFactor = 1f

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = true
    }

    fun setGlassAlpha(pct: Int) {
        glassAlphaFactor = (pct / 100f).coerceIn(0.35f, 1f)
        invalidate()
    }

    fun setProgressFromPager(p: Float) {
        if (!isInteracting) {
            progress = p.coerceIn(0f, 3f)
            invalidate()
        }
    }

    fun finishSettle(idx: Int) {
        isInteracting = false
        isDragging = false
        progress = idx.toFloat().coerceIn(0f, 3f)
        dragStretch = 0f
        pressGlow = 0f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val rectLeft = fdp(10f)
        val rectRight = width - fdp(10f)
        val innerPad = fdp(8f)
        val innerLeft = rectLeft + innerPad
        val innerW = (rectRight - rectLeft) - innerPad * 2f
        val tabW = innerW / 4f
        if (tabW <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isInteracting = true
                isDragging = false
                downX = event.x
                downY = event.y
                startProgress = progress
                downTab = ((event.x - innerLeft) / tabW).toInt().coerceIn(0, 3)
                pressGlow = 1f
                dragStretch = 0f
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (!isDragging && abs(dx) > touchSlop && abs(dx) > abs(dy) * 0.75f) {
                    isDragging = true
                }
                if (isDragging) {
                    var p = startProgress + dx / tabW
                    if (p < 0f) {
                        p *= 0.32f
                    } else if (p > 3f) {
                        p = 3f + (p - 3f) * 0.32f
                    }
                    progress = p
                    dragStretch = 1f
                    onDragProgress?.invoke(p.coerceIn(0f, 3f))
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val target: Int
                if (!isDragging) {
                    target = downTab
                } else {
                    target = if (abs(vx) > 420f) {
                        if (vx < 0f) ceil(progress).toInt() else floor(progress).toInt()
                    } else {
                        round(progress).toInt()
                    }.coerceIn(0, 3)
                }

                isInteracting = false
                isDragging = false
                dragStretch = 0f
                pressGlow = 0f
                onRequestSettle?.invoke(target)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        rect.set(fdp(10f), fdp(7f), w - fdp(10f), h - fdp(11f))
        val radius = rect.height() / 2f

        val innerPad = fdp(8f)
        val innerLeft = rect.left + innerPad
        val innerW = rect.width() - innerPad * 2f
        val tabW = innerW / 4f

        val glassA = { a: Int -> (a * glassAlphaFactor).toInt().coerceIn(0, 255) }

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.argb(glassA(135), 0, 0, 0)
        paint.setShadowLayer(fdp(18f), 0f, fdp(8f), Color.argb(150, 0, 0, 0))
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.clearShadowLayer()

        paint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(
                Color.argb(glassA(145), 235, 248, 255),
                Color.argb(glassA(88), 130, 175, 215),
                Color.argb(glassA(145), 22, 36, 52),
                Color.argb(glassA(185), 9, 15, 24)
            ),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)

        val activeCx = innerLeft + (progress + 0.5f) * tabW
        val activeCy = rect.centerY()
        paint.shader = RadialGradient(
            activeCx, activeCy, tabW * 0.78f,
            intArrayOf(
                withAlpha(accentColor, glassA(95)),
                withAlpha(accentColor, 0)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, paint)

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        glossRect.set(rect.left + fdp(6f), rect.top + fdp(1.5f), rect.right - fdp(6f), rect.top + rect.height() * 0.52f)
        paint.shader = LinearGradient(
            glossRect.left, glossRect.top, glossRect.left, glossRect.bottom,
            intArrayOf(
                Color.argb(glassA(115), 255, 255, 255),
                Color.argb(glassA(35), 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(glossRect, glossRect.height() / 2f, glossRect.height() / 2f, paint)

        val bottomGlow = RectF(rect.left + fdp(10f), rect.bottom - rect.height() * 0.35f, rect.right - fdp(10f), rect.bottom)
        paint.shader = LinearGradient(
            bottomGlow.left, bottomGlow.top, bottomGlow.left, bottomGlow.bottom,
            intArrayOf(Color.TRANSPARENT, Color.argb(glassA(45), 180, 220, 255)),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(bottomGlow, bottomGlow.height() / 2f, bottomGlow.height() / 2f, paint)
        canvas.restore()

        paint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(
                Color.argb(235, 255, 255, 255),
                Color.argb(115, 195, 228, 255),
                Color.argb(170, 255, 255, 255)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = fdp(1.4f)
        canvas.drawRoundRect(rect, radius, radius, paint)

        insetRect.set(rect.left + fdp(1.5f), rect.top + fdp(1.5f), rect.right - fdp(1.5f), rect.bottom - fdp(1.5f))
        paint.shader = null
        paint.color = Color.argb(glassA(70), 255, 255, 255)
        paint.strokeWidth = fdp(0.9f)
        canvas.drawRoundRect(insetRect, radius - fdp(1.5f), radius - fdp(1.5f), paint)

        val frac = progress - floor(progress)
        val between = sin(frac * Math.PI).toFloat().coerceIn(0f, 1f)
        val stretchFactor = 1f + 0.10f * between + 0.06f * dragStretch
        val pressFactor = 1f - 0.03f * pressGlow
        val baseW = tabW - fdp(7f)
        val indW = (baseW * stretchFactor * pressFactor).coerceAtMost(tabW + fdp(8f))
        val indH = (rect.height() - fdp(11f)) * (1f + 0.025f * between)
        val cx = activeCx.coerceIn(innerLeft + tabW * 0.38f, rect.right - innerPad - tabW * 0.38f)
        val cy = rect.centerY()

        capsule.set(cx - indW / 2f, cy - indH / 2f, cx + indW / 2f, cy + indH / 2f)
        val cRad = indH / 2f

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = withAlpha(accentColor, 165)
        paint.setShadowLayer(fdp(12f), 0f, fdp(2f), withAlpha(accentColor, 155))
        canvas.drawRoundRect(capsule, cRad, cRad, paint)
        paint.clearShadowLayer()

        paint.shader = LinearGradient(
            capsule.left, capsule.top, capsule.left, capsule.bottom,
            intArrayOf(
                Color.argb(185, 255, 255, 255),
                withAlpha(accentColor, 150),
                withAlpha(accentColor, 105),
                Color.argb(100, 12, 24, 38)
            ),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(capsule, cRad, cRad, paint)

        val capGloss = RectF(capsule.left + fdp(5f), capsule.top + fdp(2f), capsule.right - fdp(5f), capsule.top + capsule.height() * 0.48f)
        paint.shader = LinearGradient(
            capGloss.left, capGloss.top, capGloss.left, capGloss.bottom,
            intArrayOf(Color.argb(130, 255, 255, 255), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(capGloss, capGloss.height() / 2f, capGloss.height() / 2f, paint)

        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = fdp(1.25f)
        paint.color = Color.argb(225, 255, 255, 255)
        canvas.drawRoundRect(capsule, cRad, cRad, paint)

        for (i in 0..3) {
            val tabCx = innerLeft + (i + 0.5f) * tabW
            val focus = (1f - abs(progress - i)).coerceIn(0f, 1f)
            val col = blendColor(
                Color.argb(175, 212, 226, 242),
                Color.WHITE,
                focus
            )

            val iconCy = rect.top + rect.height() * 0.36f - fdp(0.6f) * focus
            drawIcon(canvas, i, tabCx, iconCy, col, 1f + 0.05f * focus)

            textPaint.textSize = fdp(10.2f)
            textPaint.color = col
            textPaint.alpha = (175 + (80 * focus).toInt()).coerceIn(0, 255)
            canvas.drawText(titles[i], tabCx, rect.bottom - fdp(10.5f), textPaint)
        }
    }

    private fun drawIcon(c: Canvas, idx: Int, cx: Float, cy: Float, color: Int, scale: Float) {
        iconPaint.color = color
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = fdp(1.7f) * scale

        when (idx) {
            0 -> {
                val r = fdp(4f) * scale
                val top = cy - fdp(6.5f) * scale
                val bottom = cy + fdp(2.2f) * scale
                c.drawRoundRect(cx - fdp(2.9f) * scale, top, cx + fdp(2.9f) * scale, bottom, r, r, iconPaint)
                c.drawArc(cx - fdp(5.6f) * scale, cy - fdp(3.0f) * scale, cx + fdp(5.6f) * scale, cy + fdp(3.8f) * scale, 0f, 180f, false, iconPaint)
                c.drawLine(cx, cy + fdp(3.8f) * scale, cx, cy + fdp(6.2f) * scale, iconPaint)
            }
            1 -> {
                iconPaint.style = Paint.Style.FILL
                val hs = floatArrayOf(6.2f, 11.2f, 8.0f)
                for (k in 0..2) {
                    val x = cx + (k - 1) * fdp(4.4f) * scale
                    val hh = fdp(hs[k]) * scale
                    c.drawRoundRect(x - fdp(1.3f) * scale, cy - hh / 2f, x + fdp(1.3f) * scale, cy + hh / 2f, fdp(2f), fdp(2f), iconPaint)
                }
            }
            2 -> {
                val ys = floatArrayOf(cy - fdp(4.6f) * scale, cy, cy + fdp(4.6f) * scale)
                val xs = floatArrayOf(cx - fdp(2.0f) * scale, cx + fdp(2.3f) * scale, cx - fdp(1.2f) * scale)
                for (k in 0..2) {
                    iconPaint.style = Paint.Style.STROKE
                    c.drawLine(cx - fdp(6.2f) * scale, ys[k], cx + fdp(6.2f) * scale, ys[k], iconPaint)
                    iconPaint.style = Paint.Style.FILL
                    c.drawCircle(xs[k], ys[k], fdp(1.9f) * scale, iconPaint)
                }
            }
            3 -> {
                iconPaint.style = Paint.Style.FILL
                iconPath.reset()
                val r1 = fdp(6.8f) * scale
                val r2 = fdp(2.3f) * scale
                for (k in 0..7) {
                    val ang = Math.toRadians((k * 45 - 90).toDouble())
                    val rad = if (k % 2 == 0) r1 else r2
                    val px = cx + (cos(ang) * rad).toFloat()
                    val py = cy + (sin(ang) * rad).toFloat()
                    if (k == 0) iconPath.moveTo(px, py) else iconPath.lineTo(px, py)
                }
                iconPath.close()
                c.drawPath(iconPath, iconPaint)
            }
        }
    }
}

class LiveWaveformView(context: Context) : View(context) {

    var accentColor = Color.parseColor("#38BDF8")
    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d

    private val levels = FloatArray(40) { 0.08f }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barRect = RectF()
    private var shader: Shader? = null

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun push(norm: Float) {
        for (i in 0 until levels.size - 1) levels[i] = levels[i + 1]
        levels[levels.size - 1] = norm.coerceIn(0.06f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        if (shader == null) {
            shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(accentColor, Color.parseColor("#A78BFA"), accentColor),
                null,
                Shader.TileMode.CLAMP
            )
        }
        paint.shader = shader
        paint.color = accentColor
        paint.setShadowLayer(fdp(8f), 0f, 0f, withAlpha(accentColor, 140))

        val n = levels.size
        val gap = fdp(3f)
        val bw = (w - gap * (n - 1)) / n
        val cy = h / 2f

        for (i in 0 until n) {
            val bh = max(fdp(4f), levels[i] * h * 0.88f)
            val left = i * (bw + gap)
            barRect.set(left, cy - bh / 2f, left + bw, cy + bh / 2f)
            canvas.drawRoundRect(barRect, bw / 2f, bw / 2f, paint)
        }
        paint.clearShadowLayer()
    }
}

class WaveformScrubView(context: Context) : View(context) {

    var accentColor = Color.parseColor("#38BDF8")
    var onSeekStart: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var onSeekEnd: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d
    private val bars = 56
    private var heights = FloatArray(bars)
    private var progress = 0f
    private var seed = 42
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barRect = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        buildHeights()
    }

    fun setSeed(s: Int) {
        seed = s
        buildHeights()
        invalidate()
    }

    fun setHeights(newHeights: FloatArray) {
        if (newHeights.size != bars) return
        heights = newHeights.copyOf()
        invalidate()
    }

    fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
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
        if (width <= 0) return
        progress = (x / width.toFloat()).coerceIn(0f, 1f)
        onSeek?.invoke(progress)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        val gap = fdp(2.2f)
        val bw = (w - gap * (bars - 1)) / bars
        val cy = h * 0.52f

        for (i in 0 until bars) {
            val bh = max(fdp(5f), heights[i] * h * 0.78f)
            val left = i * (bw + gap)
            barRect.set(left, cy - bh / 2f, left + bw, cy + bh / 2f)

            val pos = (i + 0.5f) / bars
            if (pos <= progress) {
                paint.color = accentColor
                paint.setShadowLayer(fdp(6f), 0f, 0f, withAlpha(accentColor, 130))
            } else {
                paint.color = Color.argb(110, 190, 210, 230)
                paint.clearShadowLayer()
            }
            canvas.drawRoundRect(barRect, bw / 2f, bw / 2f, paint)
        }
        paint.clearShadowLayer()

        val px = w * progress
        paint.color = Color.WHITE
        paint.setShadowLayer(fdp(8f), 0f, 0f, accentColor)
        canvas.drawRoundRect(px - fdp(1.2f), h * 0.12f, px + fdp(1.2f), h * 0.9f, fdp(2f), fdp(2f), paint)
        canvas.drawCircle(px, cy, fdp(6.5f), paint)
        paint.clearShadowLayer()
    }
}

class GlassSlider(context: Context) : View(context) {

    var accentColor = Color.parseColor("#38BDF8")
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

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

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
        value = v.coerceIn(minVal, maxVal)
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
        val cy = h / 2f
        val pad = fdp(16f)
        val frac = if (maxVal > minVal) (value - minVal) / (maxVal - minVal) else 0f

        trackRect.set(pad, cy - fdp(3.5f), w - pad, cy + fdp(3.5f))
        paint.shader = null
        paint.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        paint.color = Color.parseColor("#44556677")
        canvas.drawRoundRect(trackRect, fdp(4f), fdp(4f), paint)

        val thumbX = pad + (w - pad * 2f) * frac
        fillRect.set(pad, cy - fdp(3.5f), thumbX, cy + fdp(3.5f))
        if (fillRect.width() > 0f) {
            paint.shader = LinearGradient(
                pad, cy, thumbX, cy,
                intArrayOf(withAlpha(accentColor, 150), accentColor),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(fillRect, fdp(4f), fdp(4f), paint)
        }

        paint.shader = null
        paint.color = accentColor
        paint.setShadowLayer(fdp(12f), 0f, 0f, accentColor)
        canvas.drawCircle(thumbX, cy, fdp(9f), paint)
        paint.clearShadowLayer()

        paint.color = Color.WHITE
        canvas.drawCircle(thumbX, cy, fdp(7.5f), paint)
        paint.color = accentColor
        canvas.drawCircle(thumbX, cy, fdp(3.2f), paint)
    }
}
