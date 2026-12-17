package com.local.sleeptalk

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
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
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

class MainActivity : Activity() {

    // 根容器与背景
    private lateinit var bgImage: ImageView
    private lateinit var bgDim: View
    private lateinit var contentHost: FrameLayout

    // 4 个页面
    private lateinit var pageListen: ScrollView
    private lateinit var pageRecordings: ScrollView
    private lateinit var pageSettings: ScrollView
    private lateinit var pageAppearance: ScrollView

    // 底部导航按钮与选中背景
    private val navButtons = mutableListOf<LinearLayout>()
    private val navIndicators = mutableListOf<View>()
    private val navLabels = mutableListOf<TextView>()
    private val navSubIcons = mutableListOf<TextView>()
    private lateinit var navBar: LinearLayout

    // 监听页控件
    private lateinit var statusPill: TextView
    private lateinit var statusDetail: TextView
    private lateinit var volumeMeter: SeekBar
    private lateinit var volumeText: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var homeSummaryText: TextView

    // 录音页播放器
    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView
    private lateinit var playerSeek: SeekBar
    private lateinit var playPauseBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var autoNextBtn: Button
    private lateinit var listStatsText: TextView
    private lateinit var filterFavBtn: Button
    private lateinit var recordingsContainer: LinearLayout

    // 设置页
    private lateinit var sensitivityLabel: TextView
    private lateinit var sensitivityBar: SeekBar
    private lateinit var thresholdText: TextView
    private lateinit var calibrateBtn: Button
    private lateinit var holdoffLabel: TextView
    private lateinit var silenceLabel: TextView
    private lateinit var maxClipLabel: TextView
    private lateinit var autoStopLabel: TextView
    private lateinit var minClipLabel: TextView
    private lateinit var filterSwitch: Switch

    // 外观页
    private lateinit var bgStatusText: TextView
    private lateinit var bgDimLabel: TextView
    private lateinit var glassAlphaLabel: TextView

    // 状态
    private var currentTab = 0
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

    // 颜色
    private val bgDark = Color.parseColor("#07131C")
    private val bgDark2 = Color.parseColor("#0D2230")
    private val cardBg = Color.parseColor("#B3122B3A")
    private val cardStroke = Color.parseColor("#55FFFFFF")
    private val accent = Color.parseColor("#38BDF8")
    private val green = Color.parseColor("#34D399")
    private val red = Color.parseColor("#FB7185")
    private val amber = Color.parseColor("#FBBF24")
    private val textMain = Color.parseColor("#F8FAFC")
    private val textSub = Color.parseColor("#CBD5E1")
    private val trackBg = Color.parseColor("#334155")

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
                statusPill.background = roundedBg(Color.parseColor("#55103B2E"), 20f, green, 1f)
                statusDetail.text = "已监听 ${fmtTime(elapsed)} · 本次保存 $count 段"
                startBtn.isEnabled = false
                startBtn.alpha = 0.45f
                stopBtn.isEnabled = true
                stopBtn.alpha = 1f
            } else {
                statusPill.text = "○ 未监听"
                statusPill.setTextColor(textSub)
                statusPill.background = roundedBg(Color.parseColor("#441B3342"), 20f, cardStroke, 1f)
                statusDetail.text = "点「开始监听」后可直接熄屏"
                startBtn.isEnabled = true
                startBtn.alpha = 1f
                stopBtn.isEnabled = false
                stopBtn.alpha = 0.45f
            }

            val threshold = sensitivityToThreshold(sensitivityBar.progress).coerceAtLeast(1)
            val ratio = (rms.toFloat() / threshold.toFloat() * 55f).coerceIn(0f, 100f)
            volumeMeter.progress = ratio.toInt()
            volumeText.text = "音量 RMS $rms  /  触发阈值 $threshold"

            val holdMin = prefs.getInt("holdoff", 0)
            val silSec = prefs.getInt("silence", 4)
            val maxSec = prefs.getInt("max_clip_sec", 30)
            val autoH = prefs.getInt("auto_stop_hours", 0)
            val filterOn = if (prefs.getBoolean("filter", true)) "开启" else "关闭"
            homeSummaryText.text =
                "灵敏度 ${sensitivityBar.progress} · 启动延迟 ${holdMin} 分钟\n" +
                "静音结束 ${silSec} 秒 · 单段最长 ${maxSec} 秒\n" +
                "自动停止 ${if (autoH == 0) "关闭" else "${autoH} 小时"} · 杂音过滤 $filterOn"

            if (count != lastKnownCount) {
                lastKnownCount = count
                if (count > 0) refreshRecordings()
            }
            handler.postDelayed(this, 450)
        }
    }

    private val playerUpdater = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && isPrepared) {
                try {
                    val pos = p.currentPosition
                    val dur = p.duration
                    if (!isUserSeeking) {
                        playerSeek.max = if (dur > 0) dur else 1
                        playerSeek.progress = pos
                    }
                    playerTime.text = "${fmtTime(pos.toLong())} / ${fmtTime(dur.toLong())}"
                } catch (_: Throwable) {
                }
            }
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)

        // 1. 背景图
        bgImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(bgImage)

        // 2. 背景默认渐变 / 暗化遮罩
        bgDim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(bgDark, bgDark2)
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(bgDim)

        // 3. 页面内容层
        contentHost = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(contentHost)

        pageListen = buildListenPage()
        pageRecordings = buildRecordingsPage()
        pageSettings = buildSettingsPage()
        pageAppearance = buildAppearancePage()

        contentHost.addView(pageListen)
        contentHost.addView(pageRecordings)
        contentHost.addView(pageSettings)
        contentHost.addView(pageAppearance)

        // 4. 底部液态玻璃导航栏
        navBar = buildLiquidGlassNavBar()
        root.addView(navBar)

        setContentView(root)

        // 应用背景与玻璃设置
        loadBackgroundSettings()
        applyGlassOpacity(prefs.getInt("glass_alpha", 88))

        // 默认打开监听页
        switchTab(0)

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

        // 状态卡片
        val statusCard = makeGlassCard()
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(makeText("监听状态", 15, textMain).apply {
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        statusPill = TextView(this).apply {
            text = "○ 未监听"
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = roundedBg(Color.parseColor("#441B3342"), 20f, cardStroke, 1f)
            setTextColor(textSub)
        }
        topRow.addView(statusPill)
        statusCard.addView(topRow)

        statusDetail = makeText("点「开始监听」后可直接熄屏", 13, textSub)
        statusCard.addView(statusDetail)

        statusCard.addView(space(8))
        volumeMeter = SeekBar(this).apply {
            isEnabled = false
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(trackBg)
        }
        statusCard.addView(volumeMeter)

        volumeText = makeText("音量 RMS 0 / 触发阈值 0", 12, textSub)
        statusCard.addView(volumeText)

        statusCard.addView(space(12))
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = makePrimaryButton("开始监听", accent, Color.parseColor("#04131C")) {
            if (hasAudioPermission()) startRecorderService() else requestPermissionsCompat()
        }
        startBtn.layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
        stopBtn = makePrimaryButton("停止监听", Color.parseColor("#55FB7185"), red) {
            stopService(Intent(this@MainActivity, RecorderService::class.java))
            RecorderService.isRunning = false
            Toast.makeText(this@MainActivity, "已停止监听", Toast.LENGTH_SHORT).show()
            refreshRecordings()
        }
        stopBtn.layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        btnRow.addView(startBtn)
        btnRow.addView(stopBtn)
        statusCard.addView(btnRow)
        root.addView(statusCard)

        // 当前设置速览
        val summaryCard = makeGlassCard()
        summaryCard.addView(makeSectionTitle("当前录音参数"))
        homeSummaryText = makeText("", 13, textSub)
        summaryCard.addView(homeSummaryText)
        root.addView(summaryCard)

        // 快捷说明
        val tipCard = makeGlassCard()
        tipCard.addView(makeSectionTitle("使用提示"))
        tipCard.addView(
            makeText(
                "1. 录音保存于 内部存储/Music/SleepTalk/（标准 .wav）\n" +
                "2. 一加手机请把本应用电池设为「无限制」并在最近任务加锁\n" +
                "3. 底部「外观」可换相册图片背景和玻璃透明度",
                13,
                textSub
            )
        )
        root.addView(tipCard)

        return scroll
    }

    // ================= 页面 2：录音 =================
    private fun buildRecordingsPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        // 播放器卡片
        val playerCard = makeGlassCard()
        playerCard.addView(makeSectionTitle("内置播放器"))

        playerTitle = makeText("未选择录音", 14, textMain)
        playerCard.addView(playerTitle)

        playerTime = makeText("00:00 / 00:00", 12, textSub)
        playerCard.addView(playerTime)

        playerSeek = SeekBar(this).apply {
            max = 1
            progress = 0
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(trackBg)
        }
        playerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    playerTime.text = "${fmtTime(progress.toLong())} / ${fmtTime(playerSeek.max.toLong())}"
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                try { player?.seekTo(seekBar?.progress ?: 0) } catch (_: Throwable) {}
            }
        })
        playerCard.addView(playerSeek)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeSmallButton("−5秒") { seekRelative(-5000) })
        playPauseBtn = makeSmallButton("▶ 播放") { togglePlayPause() }
        row1.addView(playPauseBtn)
        row1.addView(makeSmallButton("+5秒") { seekRelative(5000) })
        row1.addView(makeSmallButton("停止") {
            stopPlaybackInternal()
            refreshRecordings()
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

        // 列表卡片
        val listCard = makeGlassCard()
        listCard.addView(makeSectionTitle("录音列表"))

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

    // ================= 页面 3：设置 =================
    private fun buildSettingsPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        // 灵敏度卡片
        val sensCard = makeGlassCard()
        sensCard.addView(makeSectionTitle("灵敏度与环境校准"))

        sensitivityLabel = makeText("灵敏度：60", 13, textMain)
        sensCard.addView(sensitivityLabel)

        sensitivityBar = SeekBar(this).apply {
            max = 100
            progress = prefs.getInt("sens", 60)
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(trackBg)
        }
        sensitivityBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("sens", progress).apply()
                sensitivityLabel.text = "灵敏度：$progress"
                thresholdText.text = "触发阈值：${sensitivityToThreshold(progress)}（安静时 RMS 通常 < 200）"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        sensCard.addView(sensitivityBar)

        thresholdText = makeText("", 12, textSub)
        sensCard.addView(thresholdText)
        thresholdText.text = "触发阈值：${sensitivityToThreshold(sensitivityBar.progress)}（安静时 RMS 通常 < 200）"

        calibrateBtn = makeSmallButton("测 3 秒环境音，自动设定灵敏度") {
            calibrateEnvironment()
        }
        sensCard.addView(space(4))
        sensCard.addView(calibrateBtn)
        root.addView(sensCard)

        // 分段规则卡片
        val ruleCard = makeGlassCard()
        ruleCard.addView(makeSectionTitle("分段与自动停止"))

        holdoffLabel = makeText("启动延迟：${prefs.getInt("holdoff", 0)} 分钟", 13, textMain)
        ruleCard.addView(holdoffLabel)
        ruleCard.addView(makeSeekBar(30, prefs.getInt("holdoff", 0)) { p ->
            prefs.edit().putInt("holdoff", p).apply()
            holdoffLabel.text = "启动延迟：$p 分钟"
        })

        silenceLabel = makeText("安静结束片段：${prefs.getInt("silence", 4)} 秒", 13, textMain)
        ruleCard.addView(silenceLabel)
        ruleCard.addView(makeSeekBar(15, prefs.getInt("silence", 4), minValue = 2) { p ->
            prefs.edit().putInt("silence", p).apply()
            silenceLabel.text = "安静结束片段：$p 秒"
        })

        maxClipLabel = makeText("单段最长：${prefs.getInt("max_clip_sec", 30)} 秒", 13, textMain)
        ruleCard.addView(maxClipLabel)
        ruleCard.addView(makeSeekBar(120, prefs.getInt("max_clip_sec", 30), minValue = 10) { p ->
            prefs.edit().putInt("max_clip_sec", p).apply()
            maxClipLabel.text = "单段最长：$p 秒"
        })

        val initAuto = prefs.getInt("auto_stop_hours", 0)
        autoStopLabel = makeText(
            if (initAuto == 0) "自动停止：不自动停止" else "自动停止：$initAuto 小时后停止",
            13,
            textMain
        )
        ruleCard.addView(autoStopLabel)
        ruleCard.addView(makeSeekBar(12, initAuto) { p ->
            prefs.edit().putInt("auto_stop_hours", p).apply()
            autoStopLabel.text = if (p == 0) "自动停止：不自动停止" else "自动停止：$p 小时后停止"
        })
        root.addView(ruleCard)

        // 过滤卡片
        val filterCard = makeGlassCard()
        filterCard.addView(makeSectionTitle("杂音过滤"))

        val initMin = (prefs.getInt("min_clip_ms", 800) / 100).coerceIn(3, 30)
        minClipLabel = makeText(String.format(Locale.US, "最小有效片段：%.1f 秒", initMin / 10.0), 13, textMain)
        filterCard.addView(minClipLabel)
        filterCard.addView(makeSeekBar(30, initMin, minValue = 3) { p ->
            prefs.edit().putInt("min_clip_ms", p * 100).apply()
            minClipLabel.text = String.format(Locale.US, "最小有效片段：%.1f 秒", p / 10.0)
        })

        filterSwitch = Switch(this).apply {
            text = "过滤低音量 / 短促杂音"
            textSize = 13f
            setTextColor(textMain)
            isChecked = prefs.getBoolean("filter", true)
            thumbTintList = ColorStateList.valueOf(accent)
            trackTintList = ColorStateList.valueOf(trackBg)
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

        val bgCard = makeGlassCard()
        bgCard.addView(makeSectionTitle("背景图片"))

        bgStatusText = makeText("当前：默认深色渐变", 13, textSub)
        bgCard.addView(bgStatusText)

        val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pickRow.addView(makeSmallButton("从相册选择图片") { pickBackgroundImage() })
        pickRow.addView(makeSmallButton("恢复默认背景") {
            clearBackgroundImage()
        })
        bgCard.addView(space(6))
        bgCard.addView(pickRow)

        bgCard.addView(space(12))
        val dimVal = prefs.getInt("bg_dim", 45)
        bgDimLabel = makeText("背景暗化遮罩：$dimVal%", 13, textMain)
        bgCard.addView(bgDimLabel)
        bgCard.addView(makeSeekBar(85, dimVal) { p ->
            prefs.edit().putInt("bg_dim", p).apply()
            bgDimLabel.text = "背景暗化遮罩：$p%"
            applyBackgroundSettings()
        })
        root.addView(bgCard)

        val glassCard = makeGlassCard()
        glassCard.addView(makeSectionTitle("液态玻璃卡片透明度"))

        val glassVal = prefs.getInt("glass_alpha", 88)
        glassAlphaLabel = makeText("玻璃透明度：$glassVal%", 13, textMain)
        glassCard.addView(glassAlphaLabel)
        glassCard.addView(makeSeekBar(100, glassVal, minValue = 35) { p ->
            prefs.edit().putInt("glass_alpha", p).apply()
            glassAlphaLabel.text = "玻璃透明度：$p%"
            applyGlassOpacity(p)
        })

        glassCard.addView(space(8))
        glassCard.addView(
            makeText(
                "底部导航栏为液态玻璃样式：半透明高光渐变 + 白色描边 + 选中发光胶囊。\n" +
                "设置自定义图片后，卡片与底栏会自动透出背景图片。",
                12,
                textSub
            )
        )
        root.addView(glassCard)

        return scroll
    }

    // ================= 底部液态玻璃导航栏 =================
    private fun buildLiquidGlassNavBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            // 液态玻璃：多层半透明渐变 + 高光白边
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.argb(150, 255, 255, 255),
                    Color.argb(65, 190, 230, 255),
                    Color.argb(110, 15, 35, 55)
                )
            ).apply {
                cornerRadius = dp(34).toFloat()
                setStroke(dp(1), Color.argb(170, 255, 255, 255))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(70)
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(16), 0, dp(16), dp(18))
            }
        }

        val titles = listOf("监听", "录音", "设置", "外观")
        val icons = listOf("◉", "♪", "⚙", "✦")

        for (i in titles.indices) {
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { switchTab(i) }
            }

            val indicator = View(this).apply {
                background = if (i == 0) {
                    GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(
                            Color.argb(130, 255, 255, 255),
                            Color.argb(90, 56, 189, 248)
                        )
                    ).apply {
                        cornerRadius = dp(18).toFloat()
                        setStroke(dp(1), Color.argb(200, 255, 255, 255))
                    }
                } else {
                    roundedBg(Color.TRANSPARENT, 18f)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
            }

            val subIcon = TextView(this).apply {
                text = icons[i]
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(if (i == 0) Color.WHITE else textSub)
            }
            val label = TextView(this).apply {
                text = titles[i]
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (i == 0) Color.WHITE else textSub)
                setTypeface(typeface, if (i == 0) Typeface.BOLD else Typeface.NORMAL)
            }

            // 将内容叠在 indicator 上方
            val overlay = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            overlay.addView(subIcon)
            overlay.addView(label)

            val cell = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            cell.addView(indicator)
            cell.addView(overlay)
            cell.setOnClickListener { switchTab(i) }

            navIndicators.add(indicator)
            navSubIcons.add(subIcon)
            navLabels.add(label)
            navButtons.add(tab)
            bar.addView(cell)
        }

        return bar
    }

    private fun switchTab(index: Int) {
        currentTab = index
        pageListen.visibility = if (index == 0) View.VISIBLE else View.GONE
        pageRecordings.visibility = if (index == 1) View.VISIBLE else View.GONE
        pageSettings.visibility = if (index == 2) View.VISIBLE else View.GONE
        pageAppearance.visibility = if (index == 3) View.VISIBLE else View.GONE

        for (i in navIndicators.indices) {
            val active = i == index
            navIndicators[i].background = if (active) {
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        Color.argb(135, 255, 255, 255),
                        Color.argb(95, 56, 189, 248)
                    )
                ).apply {
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), Color.argb(210, 255, 255, 255))
                }
            } else {
                roundedBg(Color.TRANSPARENT, 18f)
            }
            navSubIcons[i].setTextColor(if (active) Color.WHITE else textSub)
            navLabels[i].setTextColor(if (active) Color.WHITE else textSub)
            navLabels[i].setTypeface(navLabels[i].typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentTab != 0) {
            switchTab(0)
        } else {
            super.onBackPressed()
        }
    }

    // ================= 自定义背景图片 =================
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
            val bmp = BitmapFactory.decodeFile(f.absolutePath)
            if (bmp != null) {
                bgImage.setImageDrawable(BitmapDrawable(resources, bmp))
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
            bgDim.background = GradientDrawable().apply {
                setColor(Color.argb(alpha, 4, 10, 18))
            }
        } else {
            bgDim.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(bgDark, bgDark2)
            )
        }
    }

    private fun applyGlassOpacity(pct: Int) {
        val alpha = (pct * 255 / 100).coerceIn(90, 255)
        for (v in glassCards) {
            v.background?.mutate()?.alpha = alpha
        }
        navBar.background?.mutate()?.alpha = alpha
    }

    // ================= 列表与播放器逻辑 =================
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
        } catch (_: Throwable) {
        }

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
        } catch (_: Throwable) {
        }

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
                background = roundedBg(Color.parseColor("#66102432"), 16f, Color.parseColor("#44FFFFFF"), 1f)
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

        try {
            val p = MediaPlayer()
            if (item.uri != null) p.setDataSource(this, item.uri)
            else if (item.path != null) p.setDataSource(item.path)
            else return

            p.prepare()
            p.setOnCompletionListener {
                if (autoNext) playNext() else {
                    stopPlaybackInternal()
                    refreshRecordings()
                }
            }

            player = p
            currentItem = item
            isPrepared = true
            isPlaying = true
            applySpeed(p)
            p.start()

            playerTitle.text = "正在播放：${item.name}"
            playPauseBtn.text = "⏸ 暂停"
            refreshRecordings()
        } catch (e: Throwable) {
            stopPlaybackInternal()
            Toast.makeText(this, "播放失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun playNext() {
        val list = displayedItems.ifEmpty { allItems }
        val curKey = currentItem?.key
        val idx = list.indexOfFirst { it.key == curKey }
        val next = if (idx >= 0 && idx + 1 < list.size) list[idx + 1] else null
        if (next != null) playItem(next) else {
            stopPlaybackInternal()
            refreshRecordings()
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
            refreshRecordings()
        } catch (_: Throwable) {
        }
    }

    private fun seekRelative(deltaMs: Int) {
        val p = player ?: return
        try {
            val dur = p.duration
            p.seekTo((p.currentPosition + deltaMs).coerceIn(0, max(0, dur)))
        } catch (_: Throwable) {
        }
    }

    private fun applySpeed(p: MediaPlayer) {
        try {
            val params = p.playbackParams
            params.setSpeed(playbackSpeed)
            p.playbackParams = params
        } catch (_: Throwable) {
        }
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
        playerSeek.max = 1
        playerSeek.progress = 0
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
        } catch (_: Throwable) {
        }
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

    // ================= 环境音校准 =================
    private fun calibrateEnvironment() {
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
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, frame * 8)
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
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
                sensitivityBar.progress = sens
                val th = sensitivityToThreshold(sens)
                Toast.makeText(this, "环境均值 $avg，已设为灵敏度 $sens（阈值 $th）", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    // ================= 权限与监听 =================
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

    // ================= UI 辅助 =================
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun space(hDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp))
    }

    private fun roundedBg(fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 1f): GradientDrawable {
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
            background = Color.TRANSPARENT
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipToPadding = false
            setPadding(dp(16), dp(16), dp(16), dp(104))
        }
        val linear = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Color.TRANSPARENT
        }
        scroll.addView(linear)
        return scroll
    }

    private fun makeGlassCard(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cardBg, 22f, cardStroke, 1f)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
            }
        }
        glassCards.add(card)
        return card
    }

    private fun makeSectionTitle(t: String): TextView {
        return makeText(t, 16, accent).apply {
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
            setTextColor(fg)
            background = roundedBg(bg, 14f, Color.argb(90, 255, 255, 255), 1f)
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
            background = roundedBg(Color.parseColor("#661B3A4B"), 12f, Color.argb(110, 255, 255, 255), 1f)
            stateListAnimator = null
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSeekBar(maxVal: Int, init: Int, minValue: Int = 0, onChange: (Int) -> Unit): SeekBar {
        return SeekBar(this).apply {
            max = maxVal
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) min = minValue
            progress = init.coerceIn(minValue, maxVal)
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(trackBg)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    onChange(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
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
