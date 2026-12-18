package com.local.sleeptalk

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    private lateinit var skipBtn: Button
    private lateinit var gainBtn: Button
    private lateinit var zoomBtn: Button
    private lateinit var timelineView: NightTimelineView
    private lateinit var nightSummaryText: TextView
    private lateinit var batchRow: LinearLayout
    private lateinit var batchInfoText: TextView
    private lateinit var selectToggleBtn: Button

    private var selectMode = false
    private val selectedKeys = mutableSetOf<String>()
    private val pendingDeletePaths = mutableListOf<String>()
    private val hourBest = arrayOfNulls<AudioItem>(24)
    private var currentWave: FloatArray? = null
    private var enhancer: LoudnessEnhancer? = null
    private var skipSilence = false
    private var skipSeekGuard = 0L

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
    private var lastVolumeWord = ""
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
        val isFavorite: Boolean,
        val tag: Int = 0,
        val peak: Int = 0,
        val isHighlight: Boolean = false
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
                    statusDetail.text = "已听了 ${fmtTime(elapsed)} · 录到 $count 段梦话"
                }
            } else if (!hasDetailIdle) {
                hasDetailIdle = true
                statusDetail.text = "点下面的「开始监听」，然后熄屏睡觉就行"
            }

            val ratio = (rms.toFloat() / threshold.toFloat()).coerceIn(0f, 1f)
            liveWave.push(ratio)
            val volWord = volumeWord(ratio)
            if (volWord != lastVolumeWord) {
                lastVolumeWord = volWord
                volumeText.text = "此刻的声音：$volWord"
            }

            if (count != lastKnownCount) {
                lastKnownCount = count
                statCountText.text = "已录\n$count 段"
                if (count > 0) refreshRecordings()
            }

            val sensNow = sensitivitySlider.intValue()
            if (sensNow != lastSensShown) {
                lastSensShown = sensNow
                statSensText.text = "灵敏度\n${sensShort(sensNow)}"
            }

            val silNow = prefs.getInt("silence", 4)
            if (silNow != lastSilShown) {
                lastSilShown = silNow
                statSilenceText.text = "说完停\n${silNow}秒"
            }

            val holdMin = prefs.getInt("holdoff", 0)
            val maxSec = prefs.getInt("max_clip_sec", 30)
            val autoH = prefs.getInt("auto_stop_hours", 0)
            val filterOn = prefs.getBoolean("filter", true)
            val key = ((holdMin * 100 + silNow) * 1000 + maxSec) * 100 + autoH * 2 + (if (filterOn) 1 else 0)
            if (key != lastSummaryKey) {
                lastSummaryKey = key
                val waitText = if (holdMin == 0) "现在立刻开始听" else "${holdMin} 分钟后才开始听"
                val stopText = if (autoH == 0) "不会自己停" else "听满 ${autoH} 小时自动停"
                val filterText = if (filterOn) "太短或太小声的杂音会自动丢掉" else "不过滤，什么都留着"
                homeSummaryText.text =
                    "• 听到说话声，自动开始录\n" +
                        "• 安静 ${silNow} 秒就结束这段，一段最长 ${maxSec} 秒\n" +
                        "• $waitText，$stopText\n" +
                        "• $filterText"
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
                            val wave = currentWave
                            if (skipSilence && wave != null && wave.isNotEmpty()) {
                                val nowMs = SystemClock.elapsedRealtime()
                                if (nowMs - skipSeekGuard > 450L) {
                                    val frac = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 0.999f)
                                    val idx = (frac * wave.size).toInt().coerceIn(0, wave.size - 1)
                                    if (wave[idx] <= 0.18f) {
                                        var j = idx + 1
                                        while (j < wave.size && wave[j] <= 0.22f) j++
                                        if (j < wave.size && j > idx) {
                                            skipSeekGuard = nowMs
                                            p.seekTo((dur.toLong() * j / wave.size).toInt())
                                        }
                                    }
                                }
                            }
                        }
                        playerTime.text = "${fmtTime(pos.toLong())} / ${fmtTime(dur.toLong())}"
                    }
                } catch (_: Throwable) {}
            }
            handler.postDelayed(this, 50)
        }
    }

    // ===== 通俗文案辅助 =====
    private fun sensShort(sens: Int): String = when {
        sens >= 72 -> "很灵敏"
        sens >= 45 -> "适中"
        else -> "保守"
    }

    private fun sensWord(sens: Int): String = when {
        sens >= 72 -> "很灵敏 · 小声说话也会录"
        sens >= 45 -> "适中 · 正常说话就会录"
        else -> "保守 · 只有比较大声音才录"
    }

    private fun volumeWord(ratio: Float): String = when {
        ratio < 0.12f -> "很安静"
        ratio < 0.35f -> "有点小声音"
        ratio < 0.70f -> "声音比较大"
        else -> "声音很大，正在录"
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

        // 底部渐隐遮罩：页面内容滚动到底部时柔和淡出，不会从玻璃条后面透出文字
        val bottomScrim = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(150)
            ).apply { gravity = Gravity.BOTTOM }
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(175, 5, 11, 18),
                    Color.argb(238, 5, 11, 18),
                    Color.argb(246, 5, 11, 18)
                )
            )
            isClickable = false
            isFocusable = false
        }
        root.addView(bottomScrim)

        navBar = LiquidGlassNavBar(this).apply {
            accentColor = accent
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(82)
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dp(16), 0, dp(16), dp(6))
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
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_AUDIO), 103)
            }
        } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 103)
        }

        refreshRecordings()
    }

    // ================= 页面 1：监听 =================
    private fun buildListenPage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("梦话监听", "睡觉时说梦话，自动帮你录下来 · $versionTag"))

        val hero = makeGlassCard()
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(makeText("现在有没有在听", 15, textMain).apply {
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

        statusDetail = makeText("点下面的「开始监听」，然后熄屏睡觉就行", 13, textSub)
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

        volumeText = makeText("此刻的声音：—", 12, textSub)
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
        statCountText = makeStatCard(statRow, "已录\n0 段")
        statSensText = makeStatCard(statRow, "灵敏度\n适中")
        statSilenceText = makeStatCard(statRow, "说完停\n4秒")
        root.addView(statRow)

        val summaryCard = makeGlassCard()
        summaryCard.addView(makeSectionTitle("自动录制规则"))
        homeSummaryText = makeText("", 13, textSub)
        summaryCard.addView(homeSummaryText)
        root.addView(summaryCard)

        val nightCard = makeGlassCard()
        nightCard.addView(makeSectionTitle("最近一晚小结"))
        nightSummaryText = makeText("睡一觉后，这里会告诉你录了几段、总共多久、哪段最响、几点最活跃。", 13, textSub)
        nightCard.addView(nightSummaryText)
        root.addView(nightCard)

        val tipCard = makeGlassCard()
        tipCard.addView(makeSectionTitle("怎么用"))
        tipCard.addView(
            makeText(
                "1. 睡前点「开始监听」，手机放床头，熄屏就行\n" +
                    "2. 你说话时会自动分段录下来，安静下来自动收尾\n" +
                    "3. 早上到「录音」里回放：拖波形、±5秒、倍速、收藏都行\n" +
                    "4. 底部玻璃条：手指按到哪就切到哪，按住左右拖也跟手\n" +
                    "5. 录好的文件在 Music/SleepTalk/ 里，也能分享和删除",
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

        root.addView(makeHeader("梦话录音", "点一条就能听 · $versionTag"))

        val playerCard = makeGlassCard()
        playerCard.addView(makeSectionTitle("播放器"))

        playerTitle = makeText("还没选录音，点下面任意一条开始听", 14, textMain)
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

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        zoomBtn = makeRowButton("放大波形") {
            if (playerScrub.zoomLevel() < 1.5f) {
                playerScrub.zoomBy(1.8f)
                zoomBtn.text = "缩小波形"
            } else {
                playerScrub.zoomBy(0f)
                zoomBtn.text = "放大波形"
            }
        }
        row3.addView(zoomBtn)
        gainBtn = makeRowButton("增强 +${prefs.getInt("play_gain_db", 0)}dB") {
            cycleGain()
        }
        row3.addView(gainBtn)
        skipBtn = makeRowButton(if (prefs.getBoolean("skip_silence", false)) "跳过静音：开" else "跳过静音：关") {
            skipSilence = !skipSilence
            prefs.edit().putBoolean("skip_silence", skipSilence).apply()
            skipBtn.text = if (skipSilence) "跳过静音：开" else "跳过静音：关"
        }
        row3.addView(skipBtn)
        playerCard.addView(row3)
        root.addView(playerCard)

        val timeCard = makeGlassCard()
        timeCard.addView(makeSectionTitle("整晚时间线（点柱子，播放那个时段最长的一段）"))
        timelineView = NightTimelineView(this).apply {
            accentColor = accent
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(124)
            ).apply { topMargin = dp(6) }
            onHourTap = { hour -> playHour(hour) }
        }
        timeCard.addView(timelineView)
        root.addView(timeCard)

        val listCard = makeGlassCard()
        listCard.addView(makeSectionTitle("录到的梦话"))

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
            Toast.makeText(this@MainActivity, "列表已更新", Toast.LENGTH_SHORT).show()
        })
        listCard.addView(ctrlRow)

        val ctrlRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        selectToggleBtn = makeRowButton("多选") {
            toggleSelectMode()
        }
        ctrlRow2.addView(selectToggleBtn)
        ctrlRow2.addView(makeRowButton("导出全部 ZIP") {
            exportZip(allItems, "all")
        })
        listCard.addView(ctrlRow2)

        batchInfoText = makeText("", 12, accent)
        batchInfoText.visibility = View.GONE
        listCard.addView(batchInfoText)

        batchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
            visibility = View.GONE
        }
        batchRow.addView(makeRowButton("全选") {
            selectedKeys.addAll(allItems.map { it.key })
            updateBatchUi()
            renderList()
        })
        batchRow.addView(makeRowButton("收藏所选") {
            favoriteSelected()
        })
        batchRow.addView(makeRowButton("删除所选") {
            val list = allItems.filter { selectedKeys.contains(it.key) }
            if (list.isEmpty()) {
                Toast.makeText(this@MainActivity, "还没选录音", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("删除所选")
                    .setMessage("确定删除选中的 ${list.size} 段录音吗？")
                    .setPositiveButton("删除") { _, _ -> deleteItems(list) }
                    .setNegativeButton("取消", null)
                    .show()
            }
        })
        batchRow.addView(makeRowButton("导出所选 ZIP") {
            val list = allItems.filter { selectedKeys.contains(it.key) }
            exportZip(list, "selected")
        })
        listCard.addView(batchRow)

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

        root.addView(makeHeader("设置", "按你的习惯调一调，不改也能直接用 · $versionTag"))

        val sensCard = makeGlassCard()
        sensCard.addView(makeSectionTitle("说话多大才录（灵敏度）"))

        val initSens = prefs.getInt("sens", 60)
        sensitivityValueText = makeText("灵敏度：$initSens · ${sensWord(initSens)}", 13, textMain)
        sensCard.addView(sensitivityValueText)

        sensitivitySlider = makeGlassSlider(
            minVal = 0f,
            maxVal = 100f,
            init = initSens.toFloat(),
            step = 1f
        ) { v ->
            prefs.edit().putInt("sens", v).apply()
            sensitivityValueText.text = "灵敏度：$v · ${sensWord(v)}"
            thresholdText.text = "往右拖更容易录到，往左拖更干净（当前触发线 ${sensitivityToThreshold(v)}）"
        }
        sensCard.addView(sensitivitySlider)

        thresholdText = makeText(
            "往右拖更容易录到，往左拖更干净（当前触发线 ${sensitivityToThreshold(initSens)}）",
            12,
            textSub
        )
        sensCard.addView(thresholdText)

        calibrateBtn = makeSmallButton("自动听 3 秒环境音，帮我选灵敏度") {
            calibrateEnvironment()
        }
        calibrateBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(44)
        ).apply { topMargin = dp(6) }
        sensCard.addView(calibrateBtn)

        val recommendBtn = makeSmallButton("套用推荐设置（省心，不用自己想）") {
            prefs.edit()
                .putInt("holdoff", 0)
                .putInt("silence", 4)
                .putInt("max_clip_sec", 30)
                .putInt("auto_stop_hours", 8)
                .putInt("min_clip_ms", 800)
                .putBoolean("filter", true)
                .apply()
            Toast.makeText(
                this@MainActivity,
                "已套用推荐设置：立刻开始听、说完安静 4 秒收尾、单段最长 30 秒、听满 8 小时自动停、自动过滤杂音",
                Toast.LENGTH_LONG
            ).show()
            recreate()
        }
        recommendBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(44)
        ).apply { topMargin = dp(6) }
        sensCard.addView(recommendBtn)
        root.addView(sensCard)

        val recCard = makeGlassCard()
        recCard.addView(makeSectionTitle("录音音质与麦克风"))

        val qLabel = makeText("音质：${qualityWord(prefs.getInt("rec_quality", 0))}", 13, textMain)
        recCard.addView(qLabel)
        val qRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        qRow.addView(makeRowButton("高清 16k") {
            prefs.edit().putInt("rec_quality", 0).apply()
            qLabel.text = "音质：${qualityWord(0)}"
        })
        qRow.addView(makeRowButton("标准 12k") {
            prefs.edit().putInt("rec_quality", 1).apply()
            qLabel.text = "音质：${qualityWord(1)}"
        })
        qRow.addView(makeRowButton("省空间 8k") {
            prefs.edit().putInt("rec_quality", 2).apply()
            qLabel.text = "音质：${qualityWord(2)}"
        })
        recCard.addView(qRow)

        recCard.addView(space(6))
        val srcLabel = makeText("麦克风模式：${sourceWord(prefs.getInt("audio_source", 1))}", 13, textMain)
        recCard.addView(srcLabel)
        val srcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        srcRow.addView(makeRowButton("标准") {
            prefs.edit().putInt("audio_source", 1).apply()
            srcLabel.text = "麦克风模式：${sourceWord(1)}"
        })
        srcRow.addView(makeRowButton("语音优化") {
            prefs.edit().putInt("audio_source", 6).apply()
            srcLabel.text = "麦克风模式：${sourceWord(6)}"
        })
        srcRow.addView(makeRowButton("原始未处理") {
            prefs.edit().putInt("audio_source", 9).apply()
            srcLabel.text = "麦克风模式：${sourceWord(9)}"
        })
        recCard.addView(srcRow)
        recCard.addView(makeText("换音质或麦克风模式后，重新点一次「开始监听」才会生效。", 12, textSub))
        root.addView(recCard)

        val ruleCard = makeGlassCard()
        ruleCard.addView(makeSectionTitle("什么时候开始听、什么时候收尾"))

        val initHold = prefs.getInt("holdoff", 0)
        val holdLabel = makeText(
            if (initHold == 0) "躺下后立刻开始听" else "躺下后等 $initHold 分钟再开始听（免得把上床的动静录进去）",
            13,
            textMain
        )
        ruleCard.addView(holdLabel)
        ruleCard.addView(makeGlassSlider(0f, 30f, initHold.toFloat(), 1f) { v ->
            prefs.edit().putInt("holdoff", v).apply()
            holdLabel.text = if (v == 0) "躺下后立刻开始听" else "躺下后等 $v 分钟再开始听（免得把上床的动静录进去）"
        })

        val initSil = prefs.getInt("silence", 4)
        val silLabel = makeText("说完安静 $initSil 秒，就自动结束这一段", 13, textMain)
        ruleCard.addView(silLabel)
        ruleCard.addView(makeGlassSlider(2f, 15f, initSil.toFloat(), 1f) { v ->
            prefs.edit().putInt("silence", v).apply()
            silLabel.text = "说完安静 $v 秒，就自动结束这一段"
        })

        val initMax = prefs.getInt("max_clip_sec", 30)
        val maxLabel = makeText("一段最长录 $initMax 秒", 13, textMain)
        ruleCard.addView(maxLabel)
        ruleCard.addView(makeGlassSlider(10f, 120f, initMax.toFloat(), 5f) { v ->
            prefs.edit().putInt("max_clip_sec", v).apply()
            maxLabel.text = "一段最长录 $v 秒"
        })

        val initAuto = prefs.getInt("auto_stop_hours", 0)
        val autoLabel = makeText(
            if (initAuto == 0) "听多久都不会自己停" else "听满 $initAuto 小时自动停",
            13,
            textMain
        )
        ruleCard.addView(autoLabel)
        ruleCard.addView(makeGlassSlider(0f, 12f, initAuto.toFloat(), 1f) { v ->
            prefs.edit().putInt("auto_stop_hours", v).apply()
            autoLabel.text = if (v == 0) "听多久都不会自己停" else "听满 $v 小时自动停"
        })

        val preVal = prefs.getInt("pre_roll_sec", 3)
        val preLabel = makeText("每段开头往前多留 $preVal 秒（梦话开头不容易被切掉）", 13, textMain)
        ruleCard.addView(preLabel)
        ruleCard.addView(makeGlassSlider(1f, 10f, preVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("pre_roll_sec", v).apply()
            preLabel.text = "每段开头往前多留 $v 秒（梦话开头不容易被切掉）"
        })

        val postVal = prefs.getInt("post_roll_sec", 1)
        val postLabel = makeText("说完后再多留 $postVal 秒尾音", 13, textMain)
        ruleCard.addView(postLabel)
        ruleCard.addView(makeGlassSlider(0f, 3f, postVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("post_roll_sec", v).apply()
            postLabel.text = "说完后再多留 $v 秒尾音"
        })

        val batVal = prefs.getInt("battery_min_pct", 0)
        val batLabel = makeText(if (batVal == 0) "电量保护：关闭" else "电量低于 $batVal% 就自动停止监听", 13, textMain)
        ruleCard.addView(batLabel)
        ruleCard.addView(makeGlassSlider(0f, 30f, batVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("battery_min_pct", v).apply()
            batLabel.text = if (v == 0) "电量保护：关闭" else "电量低于 $v% 就自动停止监听"
        })

        val stoVal = prefs.getInt("storage_min_mb", 200)
        val stoLabel = makeText(if (stoVal == 0) "空间保护：关闭" else "剩余空间少于 $stoVal MB 就自动停止监听", 13, textMain)
        ruleCard.addView(stoLabel)
        ruleCard.addView(makeGlassSlider(0f, 2000f, stoVal.toFloat(), 100f) { v ->
            prefs.edit().putInt("storage_min_mb", v).apply()
            stoLabel.text = if (v == 0) "空间保护：关闭" else "剩余空间少于 $v MB 就自动停止监听"
        })
        root.addView(ruleCard)

        val filterCard = makeGlassCard()
        filterCard.addView(makeSectionTitle("自动丢掉没用的声音"))

        val initMinTenths = (prefs.getInt("min_clip_ms", 800) / 100).coerceIn(3, 30)
        val minLabel = makeText(
            String.format(Locale.US, "短于 %.1f 秒的声音不保存", initMinTenths / 10.0),
            13,
            textMain
        )
        filterCard.addView(minLabel)
        filterCard.addView(makeGlassSlider(3f, 30f, initMinTenths.toFloat(), 1f) { v ->
            prefs.edit().putInt("min_clip_ms", v * 100).apply()
            minLabel.text = String.format(Locale.US, "短于 %.1f 秒的声音不保存", v / 10.0)
        })

        val evInit = (prefs.getInt("min_event_ms", 120) / 100).coerceIn(0, 20)
        val evLabel = makeText(
            if (evInit == 0) "持续多短的响声都算数" else "持续不到 ${evInit / 10.0} 秒的响声直接忽略（翻身、咳嗽、床板响）",
            13,
            textMain
        )
        filterCard.addView(evLabel)
        filterCard.addView(makeGlassSlider(0f, 20f, evInit.toFloat(), 1f) { v ->
            prefs.edit().putInt("min_event_ms", v * 100).apply()
            evLabel.text = if (v == 0) "持续多短的响声都算数" else "持续不到 ${v / 10.0} 秒的响声直接忽略（翻身、咳嗽、床板响）"
        })

        filterSwitch = Switch(this).apply {
            text = "自动丢掉太小声、太短的杂音（推荐开）"
            textSize = 13f
            setTextColor(textMain)
            isChecked = prefs.getBoolean("filter", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("filter", checked).apply()
            }
        }
        filterCard.addView(space(6))
        filterCard.addView(filterSwitch)

        filterCard.addView(space(4))
        filterCard.addView(Switch(this).apply {
            text = "只保留持续说话声（忽略翻身、咳嗽等短促声）"
            textSize = 13f
            setTextColor(textMain)
            isChecked = prefs.getBoolean("voice_only", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("voice_only", checked).apply()
            }
        })
        filterCard.addView(Switch(this).apply {
            text = "自动截掉录音开头和结尾没声音的部分（推荐开）"
            textSize = 13f
            setTextColor(textMain)
            isChecked = prefs.getBoolean("trim_head_tail", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("trim_head_tail", checked).apply()
            }
        })
        filterCard.addView(Switch(this).apply {
            text = "自动适应房间底噪（环境变吵时阈值跟着提高）"
            textSize = 13f
            setTextColor(textMain)
            isChecked = prefs.getBoolean("adaptive_floor", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("adaptive_floor", checked).apply()
            }
        })
        root.addView(filterCard)

        val cleanCard = makeGlassCard()
        cleanCard.addView(makeSectionTitle("自动清理旧录音"))

        val cdInit = prefs.getInt("clean_days", 0)
        val cdLabel = makeText(if (cdInit == 0) "保留多久：一直保留" else "保留多久：只留最近 $cdInit 天（更早的自动删）", 13, textMain)
        cleanCard.addView(cdLabel)
        cleanCard.addView(makeGlassSlider(0f, 30f, cdInit.toFloat(), 1f) { v ->
            prefs.edit().putInt("clean_days", v).apply()
            cdLabel.text = if (v == 0) "保留多久：一直保留" else "保留多久：只留最近 $v 天（更早的自动删）"
        })

        val cmInit = prefs.getInt("clean_mb", 0)
        val cmLabel = makeText(if (cmInit == 0) "容量上限：不限制" else "容量上限：${cmInit} MB（超了就删最旧的）", 13, textMain)
        cleanCard.addView(cmLabel)
        cleanCard.addView(makeGlassSlider(0f, 2000f, cmInit.toFloat(), 100f) { v ->
            prefs.edit().putInt("clean_mb", v).apply()
            cmLabel.text = if (v == 0) "容量上限：不限制" else "容量上限：${v} MB（超了就删最旧的）"
        })

        val cleanNowBtn = makeSmallButton("现在清理一次") { runAutoClean(true) }
        cleanNowBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(44)
        ).apply { topMargin = dp(6) }
        cleanCard.addView(cleanNowBtn)
        cleanCard.addView(makeText("每次打开 App 会自动清理一次；删掉的录音不会进回收站。", 12, textSub))
        root.addView(cleanCard)

        return scroll
    }

    // ================= 页面 4：外观 =================
    private fun buildAppearancePage(): ScrollView {
        val scroll = makePageScroll()
        val root = scroll.getChildAt(0) as LinearLayout

        root.addView(makeHeader("外观", "换个颜色和背景，看着舒服就行 · $versionTag"))

        val themeCard = makeGlassCard()
        themeCard.addView(makeSectionTitle("主题颜色（点一下换色）"))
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
        bgCard.addView(makeSectionTitle("背景图（想换就换）"))

        bgStatusText = makeText("现在用的是默认深色背景", 13, textSub)
        bgCard.addView(bgStatusText)

        val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pickRow.addView(makeRowButton("从相册选一张") { pickBackgroundImage() })
        pickRow.addView(makeRowButton("换回默认背景") { clearBackgroundImage() })
        bgCard.addView(space(6))
        bgCard.addView(pickRow)

        val dimVal = prefs.getInt("bg_dim", 45)
        val dimLabel = makeText("背景压暗：$dimVal%（数字大一点，字更清楚）", 13, textMain)
        bgCard.addView(space(10))
        bgCard.addView(dimLabel)
        bgCard.addView(makeGlassSlider(0f, 85f, dimVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("bg_dim", v).apply()
            dimLabel.text = "背景压暗：$v%（数字大一点，字更清楚）"
            applyBackgroundSettings()
        })
        root.addView(bgCard)

        val glassCard = makeGlassCard()
        glassCard.addView(makeSectionTitle("底部玻璃条"))

        val glassVal = prefs.getInt("glass_alpha", 88)
        val glassLabel = makeText("玻璃不透明度：$glassVal%（越高越不透字）", 13, textMain)
        glassCard.addView(glassLabel)
        glassCard.addView(makeGlassSlider(35f, 100f, glassVal.toFloat(), 1f) { v ->
            prefs.edit().putInt("glass_alpha", v).apply()
            glassLabel.text = "玻璃不透明度：$v%（越高越不透字）"
            applyGlassOpacity(v)
        })

        glassCard.addView(space(8))
        glassCard.addView(
            makeText(
                "底部玻璃条怎么玩：\n" +
                    "• 手指按到哪个按钮，就立刻切到那一页\n" +
                    "• 按住不松左右滑，页面和发光胶囊跟着手指走\n" +
                    "• 松手会自己滑到最近的一页\n" +
                    "• 玻璃条以外的空白处，手指可以正常滚动页面",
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
        if (requestCode == REQ_DELETE_MEDIA) {
            finishDeleteConsent()
            return
        }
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
            if (::bgStatusText.isInitialized) bgStatusText.text = "现在用的是默认深色背景"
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
                    if (::bgStatusText.isInitialized) bgStatusText.text = "现在用的是你选的图片"
                } else {
                    bgImage.setImageDrawable(null)
                    bgImage.visibility = View.GONE
                    if (::bgStatusText.isInitialized) bgStatusText.text = "现在用的是默认深色背景"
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
                    items.add(
                        AudioItem(
                            key, uri, null, name, dateMs, dur, size, favorites.contains(key),
                            prefs.getInt("tag_$name", 0), prefs.getInt("peak_$name", 0)
                        )
                    )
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
                    items.add(
                        AudioItem(
                            key, null, f.absolutePath, f.name, f.lastModified(), dur, size, favorites.contains(key),
                            prefs.getInt("tag_${f.name}", 0), prefs.getInt("peak_${f.name}", 0)
                        )
                    )
                }
            }
        } catch (_: Throwable) {}

        // 高光片段：峰值最大的前 3 段，默认置顶
        val ranked = items.sortedByDescending { it.peak.toLong() * 100000L + it.durationMs }
        val topKeys = ranked.take(3).map { it.key }.toSet()
        val marked = items.map { it.copy(isHighlight = it.peak > 0 && topKeys.contains(it.key)) }
        val highlightTop = prefs.getBoolean("highlight_top", true)
        allItems = if (highlightTop) {
            marked.sortedWith(compareByDescending<AudioItem> { it.isHighlight }.thenByDescending { it.timeMs })
        } else {
            marked.sortedByDescending { it.timeMs }
        }
        renderList()
    }

    private fun renderList() {
        displayedItems = if (showFavoritesOnly) allItems.filter { it.isFavorite } else allItems
        val totalDur = allItems.sumOf { it.durationMs }
        listStatsText.text = "共 ${allItems.size} 段 · 总时长 ${fmtTime(totalDur)} · 当前显示 ${displayedItems.size} 段"
        updateBatchUi()
        updateTimeline()
        updateNightSummary()

        recordingsContainer.removeAllViews()
        if (displayedItems.isEmpty()) {
            recordingsContainer.addView(
                makeText(
                    if (showFavoritesOnly) {
                        "还没有收藏的录音，点某条下面的「☆ 收藏」就能收藏。"
                    } else {
                        "还没有录音。到「监听」页点「开始监听」，睡一觉就有了。"
                    },
                    13,
                    textSub
                )
            )
            return
        }

        for (item in displayedItems.take(100)) {
            val selected = selectedKeys.contains(item.key)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    if (selected) {
                        intArrayOf(Color.argb(190, 22, 78, 96), Color.argb(170, 14, 52, 70))
                    } else {
                        intArrayOf(Color.argb(150, 26, 52, 72), Color.argb(130, 12, 30, 44))
                    }
                ).apply {
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), if (selected) accent else cardStroke)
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
            val playTag = when {
                isCurrent && isPlaying -> "▶ 播放中"
                isCurrent -> "⏸ 已暂停"
                item.isFavorite -> "★ 已收藏"
                else -> ""
            }
            val tagWord = tagName(item.tag)
            val extra = StringBuilder()
            if (tagWord.isNotEmpty()) extra.append(" · ").append(tagWord)
            if (item.isHighlight) extra.append(" · ✨高光")

            card.addView(
                makeText(
                    "${fmtDate(item.timeMs)} · ${fmtTime(item.durationMs)} · ${fmtSize(item.sizeBytes)}$extra $playTag",
                    11,
                    if (isCurrent) amber else textSub
                )
            )
            card.addView(makeText(item.name, 14, textMain))

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (selectMode) {
                row.addView(makeRowButton(if (selected) "☑ 已选中（点一下取消）" else "☐ 点一下选中它") {
                    if (selected) selectedKeys.remove(item.key) else selectedKeys.add(item.key)
                    updateBatchUi()
                    renderList()
                })
            } else {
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
            }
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
            applyGain()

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
            val amps = WavReader.readWaveform(this, uri, path, 256)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (currentItem?.key != key) return@runOnUiThread
                if (amps != null && amps.isNotEmpty()) {
                    currentWave = amps
                    playerScrub.setWave(amps)
                } else {
                    currentWave = null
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
                applyGain()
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
        try { enhancer?.release() } catch (_: Throwable) {}
        enhancer = null
        currentWave = null
        player = null
        currentItem = null
        isPrepared = false
        isPlaying = false
        if (::playPauseBtn.isInitialized) playPauseBtn.text = "▶ 播放"
        if (::playerTitle.isInitialized) playerTitle.text = "还没选录音，点下面任意一条开始听"
        if (::playerTime.isInitialized) playerTime.text = "00:00 / 00:00"
        if (::zoomBtn.isInitialized) zoomBtn.text = "放大波形"
        if (::playerScrub.isInitialized) {
            playerScrub.zoomBy(0f)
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
            .setMessage("确定删除 ${item.name} 吗？（会同时删除手机里的文件）")
            .setPositiveButton("删除") { _, _ -> deleteRecordings(listOf(item), true, true) }
            .setNegativeButton("取消", null)
            .show()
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
        calibrateBtn.text = "正在听环境音，请安静 3 秒..."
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
                calibrateBtn.text = "自动听 3 秒环境音，帮我选灵敏度"
                if (samples == 0) {
                    Toast.makeText(this, "没听到麦克风声音，请检查麦克风权限", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val avg = (sum / samples).toInt()
                val target = max(350, max(avg * 3, maxRms * 2 + 200))
                val sens = thresholdToSensitivity(target).coerceIn(20, 90)
                sensitivitySlider.setValue(sens.toFloat(), true)
                Toast.makeText(this, "已经按房间的安静程度帮你调好了：${sensShort(sens)}（${sensWord(sens)}）", Toast.LENGTH_LONG).show()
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
        } else if (requestCode == 103) {
            // 拿到音频读取权限后，重新扫描所有旧录音（方便查看和彻底删除）
            refreshRecordings()
        }
    }

    override fun onResume() {
        super.onResume()
        skipSilence = prefs.getBoolean("skip_silence", false)
        refreshRecordings()
        runAutoClean(false)
        handler.removeCallbacks(updater)
        handler.removeCallbacks(playerUpdater)
        handler.post(updater)
        handler.post(playerUpdater)
        if (intent?.getBooleanExtra("play_latest", false) == true) {
            intent?.removeExtra("play_latest")
            val first = allItems.firstOrNull()
            if (first != null) {
                handler.postDelayed({ if (!isFinishing) playItem(first) }, 350)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("play_latest", false)) {
            intent.removeExtra("play_latest")
            val first = allItems.firstOrNull()
            if (first != null) playItem(first)
        }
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

    // ===== 新增功能辅助 =====
    private fun qualityWord(q: Int): String = when (q) {
        1 -> "标准 12kHz（文件小一点）"
        2 -> "省空间 8kHz（文件最小）"
        else -> "高清 16kHz（最清楚）"
    }

    private fun sourceWord(s: Int): String = when (s) {
        6 -> "语音优化（系统可能压掉轻声）"
        9 -> "原始未处理（最保真，可能带环境声）"
        else -> "标准麦克风（默认）"
    }

    private fun tagName(tag: Int): String = when (tag) {
        1 -> "疑似梦话"
        2 -> "疑似鼾声"
        3 -> "环境噪音"
        4 -> "翻身杂音"
        else -> ""
    }

    private fun cycleGain() {
        val cur = prefs.getInt("play_gain_db", 0)
        val next = when (cur) {
            0 -> 6
            6 -> 12
            12 -> 20
            else -> 0
        }
        prefs.edit().putInt("play_gain_db", next).apply()
        if (::gainBtn.isInitialized) gainBtn.text = "增强 +${next}dB"
        applyGain()
        Toast.makeText(
            this,
            if (next == 0) "已关闭声音增强" else "播放增强 +${next}dB，小声音会听得更清楚",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun applyGain() {
        val db = prefs.getInt("play_gain_db", 0)
        val p = player
        try {
            if (p == null || db <= 0) {
                try { enhancer?.release() } catch (_: Throwable) {}
                enhancer = null
                return
            }
            val e = enhancer ?: LoudnessEnhancer(p.audioSessionId).also { enhancer = it }
            e.setTargetGain(db * 100)
            e.enabled = true
        } catch (_: Throwable) {}
    }

    private fun hourOf(ms: Long): Int {
        return try {
            SimpleDateFormat("H", Locale.getDefault()).format(Date(ms)).toIntOrNull()?.coerceIn(0, 23) ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun updateTimeline() {
        val buckets = FloatArray(24)
        for (i in 0 until 24) hourBest[i] = null
        for (it in allItems) {
            if (it.timeMs <= 0) continue
            val h = hourOf(it.timeMs)
            buckets[h] += (it.durationMs / 1000f).coerceAtLeast(0.2f)
            val cur = hourBest[h]
            if (cur == null || it.durationMs > cur.durationMs) hourBest[h] = it
        }
        if (::timelineView.isInitialized) timelineView.setData(buckets)
    }

    private fun playHour(hour: Int) {
        val best = hourBest.getOrNull(hour)
        if (best == null) {
            Toast.makeText(this, "$hour 点这个时段没有录音", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "播放 $hour 点最长的一段（${fmtTime(best.durationMs)}）", Toast.LENGTH_SHORT).show()
            playItem(best)
        }
    }

    private fun updateNightSummary() {
        if (!::nightSummaryText.isInitialized) return
        val now = System.currentTimeMillis()
        val recent = allItems.filter { it.timeMs > 0 && now - it.timeMs <= 14L * 3600_000L }
        if (recent.isEmpty()) {
            nightSummaryText.text = "最近 14 小时还没有录音。睡一觉后这里会显示：录了几段、总共多久、哪段最响、几点最活跃。"
            return
        }
        val totalMs = recent.sumOf { it.durationMs }
        val loudest = recent.maxByOrNull { it.peak }
        val loudText = if (loudest != null && loudest.peak > 0) {
            "最响一段：${fmtTime(loudest.durationMs)}（${fmtDate(loudest.timeMs)}）"
        } else {
            "最响一段：暂无数据"
        }
        val byHour = recent.groupBy { hourOf(it.timeMs) }
        val hot = byHour.maxByOrNull { it.value.size }
        val hotText = if (hot != null) "最活跃时段：${hot.key} 点左右（${hot.value.size} 段）" else ""
        nightSummaryText.text = "最近 14 小时：共 ${recent.size} 段 · 总时长 ${fmtTime(totalMs)}\n$loudText\n$hotText"
    }

    private fun toggleSelectMode() {
        selectMode = !selectMode
        selectedKeys.clear()
        if (::selectToggleBtn.isInitialized) selectToggleBtn.text = if (selectMode) "退出多选" else "多选"
        if (::batchRow.isInitialized) batchRow.visibility = if (selectMode) View.VISIBLE else View.GONE
        if (::batchInfoText.isInitialized) batchInfoText.visibility = if (selectMode) View.VISIBLE else View.GONE
        updateBatchUi()
        renderList()
    }

    private fun updateBatchUi() {
        if (::batchInfoText.isInitialized && selectMode) {
            batchInfoText.text = "已选 ${selectedKeys.size} 段（在上面的列表里点某一条即可选中）"
        }
    }

    private fun favoriteSelected() {
        val keys = selectedKeys.toSet()
        if (keys.isEmpty()) {
            Toast.makeText(this, "还没选录音", Toast.LENGTH_SHORT).show()
            return
        }
        val set = (prefs.getStringSet("favorites", emptySet()) ?: emptySet()).toMutableSet()
        set.addAll(keys)
        prefs.edit().putStringSet("favorites", set).apply()
        allItems = allItems.map { if (keys.contains(it.key)) it.copy(isFavorite = true) else it }
        Toast.makeText(this, "已收藏 ${keys.size} 段", Toast.LENGTH_SHORT).show()
        updateBatchUi()
        renderList()
    }

    private fun deleteItems(list: List<AudioItem>) {
        if (list.isEmpty()) {
            Toast.makeText(this, "还没选录音", Toast.LENGTH_SHORT).show()
            return
        }
        deleteRecordings(list, true, true)
    }

    /** 取 MediaStore 录音对应的真实文件路径，用于二次确认文件是否真的删掉了 */
    @Suppress("DEPRECATION")
    private fun resolveFilePath(item: AudioItem): String? {
        val p = item.path
        if (!p.isNullOrEmpty()) return p
        val uri = item.uri ?: return null
        var res: String? = null
        try {
            contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                    if (idx >= 0) res = c.getString(idx)
                }
            }
        } catch (_: Throwable) {}
        return res
    }

    /**
     * 彻底删除录音：删 MediaStore 记录 + 删物理文件 + 回读确认文件是否还在；
     * 系统不让直接删（比如重装 App 前的旧文件）时，弹出系统确认框让用户一键同意删除。
     */
    private fun deleteRecordings(list: List<AudioItem>, askUser: Boolean, showToast: Boolean) {
        if (list.isEmpty()) return
        val needConsent = ArrayList<Uri>()
        val leftovers = ArrayList<String>()
        var deleted = 0
        for (item in list) {
            if (currentItem?.key == item.key) stopPlaybackInternal()
            val uri = item.uri
            val path = resolveFilePath(item)
            if (uri != null) {
                var securityBlocked = false
                try {
                    contentResolver.delete(uri, null, null)
                } catch (_: SecurityException) {
                    securityBlocked = true
                } catch (_: Throwable) {}
                if (path != null && path.isNotEmpty()) {
                    try {
                        val f = File(path)
                        if (f.exists()) f.delete()
                    } catch (_: Throwable) {}
                }
                val stillThere: Boolean = if (path != null && path.isNotEmpty()) {
                    File(path).exists()
                } else {
                    rowExists(uri)
                }
                if (stillThere || securityBlocked) {
                    if (!needConsent.contains(uri)) needConsent.add(uri)
                    if (path != null && path.isNotEmpty()) leftovers.add(path)
                } else {
                    deleted++
                }
            } else if (item.path != null) {
                val f = File(item.path)
                var ok = false
                try {
                    ok = !f.exists() || f.delete()
                } catch (_: Throwable) {}
                if (ok) deleted++ else leftovers.add(item.path)
            }
        }

        // 收藏 / 多选状态同步清理
        val keys = list.map { it.key }.toSet()
        val set = (prefs.getStringSet("favorites", emptySet()) ?: emptySet()).toMutableSet()
        set.removeAll(keys)
        prefs.edit().putStringSet("favorites", set).apply()
        selectedKeys.removeAll(keys)
        updateBatchUi()

        if (askUser && Build.VERSION.SDK_INT >= 30 && needConsent.isNotEmpty()) {
            try {
                val pi = MediaStore.createDeleteRequest(contentResolver, needConsent)
                pendingDeletePaths.clear()
                pendingDeletePaths.addAll(leftovers)
                startIntentSenderForResult(pi.intentSender, REQ_DELETE_MEDIA, null, 0, 0, 0)
                return
            } catch (_: Throwable) {}
        }

        if (askUser && (needConsent.isNotEmpty() || leftovers.isNotEmpty())) {
            val left = max(needConsent.size, leftovers.size)
            AlertDialog.Builder(this)
                .setTitle("有 $left 段没删掉")
                .setMessage("系统不允许 App 直接删除这些旧文件。\n请打开「文件管理 → 音乐/Music → SleepTalk」，手动删掉它们即可。")
                .setPositiveButton("知道了", null)
                .show()
        }

        if (showToast && deleted > 0) {
            Toast.makeText(this, "已删除 $deleted 段（文件一并清掉）", Toast.LENGTH_SHORT).show()
        }
        refreshRecordings()
    }

    private fun rowExists(uri: Uri): Boolean {
        return try {
            contentResolver.query(uri, arrayOf(MediaStore.Audio.Media._ID), null, null, null)?.use { c -> c.moveToFirst() } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun finishDeleteConsent() {
        // 用户已在系统弹窗里点了允许：再兜底删一遍残留路径并刷新
        for (p in pendingDeletePaths) {
            try {
                val f = File(p)
                if (f.exists()) f.delete()
            } catch (_: Throwable) {}
        }
        pendingDeletePaths.clear()
        Toast.makeText(this, "已删除，空间已释放", Toast.LENGTH_SHORT).show()
        refreshRecordings()
    }

    private fun exportZip(items: List<AudioItem>, label: String) {
        if (items.isEmpty()) {
            Toast.makeText(this, "没有可导出的录音", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在打包 ${items.size} 段，稍等一下…", Toast.LENGTH_SHORT).show()
        val snapshot = items.toList()
        Thread {
            var msg = "导出失败"
            try {
                val zipName = "SleepTalk_${label}_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".zip"
                val tmp = File(cacheDir, zipName)
                ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                    for (it in snapshot) {
                        var ins: java.io.InputStream? = null
                        try {
                            val uri = it.uri
                            val path = it.path
                            ins = if (uri != null) contentResolver.openInputStream(uri) else path?.let { File(it).inputStream() }
                            if (ins != null) {
                                zos.putNextEntry(ZipEntry(it.name))
                                ins.copyTo(zos)
                                zos.closeEntry()
                            }
                        } catch (_: Throwable) {
                        } finally {
                            try { ins?.close() } catch (_: Throwable) {}
                        }
                    }
                }
                var saved = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, zipName)
                            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/SleepTalk")
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { out ->
                                FileInputStream(tmp).use { input -> input.copyTo(out) }
                            }
                            values.clear()
                            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                            contentResolver.update(uri, values, null, null)
                            saved = true
                            msg = "已导出：下载/SleepTalk/$zipName"
                        }
                    } catch (_: Throwable) {}
                }
                if (!saved) {
                    val dir = getExternalFilesDir("Export") ?: filesDir
                    if (!dir.exists()) dir.mkdirs()
                    val dest = File(dir, zipName)
                    FileInputStream(tmp).use { input -> FileOutputStream(dest).use { out -> input.copyTo(out) } }
                    msg = "已导出到：${dest.absolutePath}"
                }
                try { tmp.delete() } catch (_: Throwable) {}
            } catch (e: Throwable) {
                msg = "导出失败：${e.message}"
            }
            runOnUiThread {
                if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun runAutoClean(manual: Boolean = false) {
        val days = prefs.getInt("clean_days", 0)
        val maxMb = prefs.getInt("clean_mb", 0)
        if (days <= 0 && maxMb <= 0) {
            if (manual) Toast.makeText(this, "先在上面设置「保留多久」或「容量上限」，才能清理", Toast.LENGTH_SHORT).show()
            return
        }
        val now = System.currentTimeMillis()
        val toDelete = mutableListOf<AudioItem>()
        val remaining = allItems.toMutableList()
        if (days > 0) {
            val cutoff = now - days * 86400_000L
            val expired = remaining.filter { it.timeMs in 1 until cutoff }
            toDelete.addAll(expired)
            remaining.removeAll(expired)
        }
        if (maxMb > 0) {
            val limit = maxMb.toLong() * 1024L * 1024L
            var total = remaining.sumOf { it.sizeBytes }
            if (total > limit) {
                for (it in remaining.sortedBy { it.timeMs }) {
                    if (total <= limit) break
                    toDelete.add(it)
                    total -= it.sizeBytes
                }
            }
        }
        if (toDelete.isEmpty()) {
            if (manual) Toast.makeText(this, "没有需要清理的旧录音", Toast.LENGTH_SHORT).show()
            return
        }
        deleteRecordings(toDelete, false, false)
        Toast.makeText(this, "已自动清理 ${toDelete.size} 段旧录音", Toast.LENGTH_SHORT).show()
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
        private const val REQ_DELETE_MEDIA = 404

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

// ============================================================
// 可拖动波形进度条（真实 WAV 波形 + 局部放大）
// ============================================================
class WaveformScrubView(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")
    var onSeekStart: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var onSeekEnd: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d
    private val cols = 64
    private var wave = FloatArray(64)
    private var progress = 0f
    private var seed = 42
    private var zoom = 1f
    private var windowStart = 0f
    private var touchDownX = 0f
    private var panStart = 0f
    private var moved = false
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

    fun setWave(amps: FloatArray) {
        if (amps.isEmpty()) return
        wave = amps.copyOf()
        invalidate()
    }

    fun setProgress(p: Float) {
        val np = p.coerceIn(0f, 1f)
        if (zoom > 1.01f) {
            val visible = 1f / zoom
            if (np < windowStart || np > windowStart + visible) {
                windowStart = (np - visible * 0.35f).coerceIn(0f, 1f - visible)
            }
        }
        if (abs(np - progress) < 0.0002f) return
        progress = np
        invalidate()
    }

    fun zoomLevel(): Float = zoom

    /** mult <= 0 复位，否则按倍数放大（最多 6 倍） */
    fun zoomBy(mult: Float) {
        val old = zoom
        zoom = if (mult <= 0f) 1f else (old * mult).coerceIn(1f, 6f)
        if (zoom <= 1.01f) {
            zoom = 1f
            windowStart = 0f
        } else {
            val center = windowStart + (1f / old) * 0.5f
            windowStart = (center - 0.5f / zoom).coerceIn(0f, 1f - 1f / zoom)
        }
        invalidate()
    }

    private fun buildHeights() {
        var r = seed
        wave = FloatArray(64)
        for (i in 0 until 64) {
            r = (r * 1103515245 + 12345) and 0x7fffffff
            val rand = (r % 100) / 100f
            val env = sin(i * 0.18f) * 0.35f + 0.65f
            wave[i] = (0.16f + 0.64f * env * (0.4f + 0.6f * rand)).coerceIn(0.15f, 0.95f)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                touchDownX = event.x
                panStart = windowStart
                moved = false
                onSeekStart?.invoke()
                if (zoom <= 1.01f) updateFromX(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (zoom > 1.01f) {
                    val dx = event.x - touchDownX
                    if (abs(dx) > fdp(4f)) moved = true
                    if (moved) {
                        val visible = 1f / zoom
                        val span = width.toFloat().coerceAtLeast(1f)
                        windowStart = (panStart - dx / span * visible).coerceIn(0f, 1f - visible)
                        invalidate()
                    }
                } else {
                    updateFromX(event.x)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (zoom > 1.01f && !moved) {
                    val visible = 1f / zoom
                    val frac = (windowStart + event.x / width.toFloat().coerceAtLeast(1f) * visible).coerceIn(0f, 1f)
                    progress = frac
                    onSeek?.invoke(frac)
                    invalidate()
                }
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
        val bw = (w - gap * (cols - 1)) / cols
        val cy = h * 0.50f
        val radius = bw / 2f

        val visible = 1f / zoom
        val start = windowStart.coerceIn(0f, 1f - visible)
        val n = wave.size

        for (i in 0 until cols) {
            val f0 = start + (i.toFloat() / cols) * visible
            val f1 = start + ((i + 1f) / cols) * visible
            val idx0 = (f0 * n).toInt().coerceIn(0, n - 1)
            val idx1 = (f1 * n).toInt().coerceIn(idx0 + 1, n)
            var peak = 0f
            var k = idx0
            while (k < idx1 && k < n) {
                if (wave[k] > peak) peak = wave[k]
                k++
            }
            val bh = max(fdp(5f), peak.coerceIn(0.12f, 1f) * h * 0.86f)
            val left = i * (bw + gap)
            barRect.set(left, cy - bh / 2f, left + bw, cy + bh / 2f)
            val mid = start + ((i + 0.5f) / cols) * visible
            paint.color = if (mid <= progress) accentColor else Color.argb(105, 190, 210, 230)
            canvas.drawRoundRect(barRect, radius, radius, paint)
        }

        if (progress >= start && progress <= start + visible) {
            val px = ((progress - start) / visible * w).coerceIn(fdp(1.2f), w - fdp(1.2f))
            paint.color = withAlpha(accentColor, 70)
            canvas.drawCircle(px, cy, fdp(13f), paint)
            paint.color = Color.WHITE
            canvas.drawRoundRect(px - fdp(1.2f), h * 0.10f, px + fdp(1.2f), h * 0.90f, fdp(2f), fdp(2f), paint)
            canvas.drawCircle(px, cy, fdp(6.5f), paint)
            paint.color = accentColor
            canvas.drawCircle(px, cy, fdp(2.8f), paint)
        }
    }
}
