package com.local.sleeptalk

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var volumeText: TextView
    private lateinit var thresholdText: TextView
    private lateinit var sensitivityLabel: TextView
    private lateinit var holdoffLabel: TextView
    private lateinit var silenceLabel: TextView
    private lateinit var maxClipLabel: TextView
    private lateinit var autoStopLabel: TextView
    private lateinit var sensBar: SeekBar
    private lateinit var calibrateBtn: Button
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var recordingsContainer: LinearLayout
    private lateinit var listStatsText: TextView
    private lateinit var filterFavBtn: Button

    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView
    private lateinit var playerSeek: SeekBar
    private lateinit var playPauseBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var autoNextBtn: Button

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

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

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
                statusText.text = "状态：监听中 | 已监听 ${fmtTime(elapsed)} | 本次保存 $count 段"
            } else {
                statusText.text = "状态：未监听"
            }
            volumeText.text = "实时音量 RMS：$rms    触发阈值：${sensitivityToThreshold(sensBar.progress)}"

            if (count != lastKnownCount) {
                lastKnownCount = count
                if (count > 0) {
                    refreshRecordings()
                }
            }

            handler.postDelayed(this, 500)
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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1D26"))
            setPadding(40, 48, 40, 64)
        }

        val scroll = ScrollView(this)
        scroll.addView(root)

        statusText = makeText("状态：未监听", 17, Color.CYAN)
        volumeText = makeText("实时音量 RMS：0", 14, Color.WHITE)
        root.addView(statusText)
        root.addView(volumeText)

        // ========== 灵敏度设置 ==========
        root.addView(makeText("\n灵敏度（越大越容易触发）", 15, Color.LTGRAY))
        sensitivityLabel = makeText("当前灵敏度：60", 15, Color.YELLOW)
        root.addView(sensitivityLabel)

        sensBar = SeekBar(this).apply {
            max = 100
            progress = prefs.getInt("sens", 60)
        }
        sensBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("sens", progress).apply()
                sensitivityLabel.text = "当前灵敏度：$progress"
                thresholdText.text = "触发阈值：${sensitivityToThreshold(progress)}（安静房间 RMS 通常 < 200，正常说话 1000~5000）"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(sensBar)

        thresholdText = makeText("", 13, Color.GRAY)
        root.addView(thresholdText)
        thresholdText.text = "触发阈值：${sensitivityToThreshold(sensBar.progress)}"

        calibrateBtn = Button(this).apply {
            text = "测 3 秒环境音并自动设定灵敏度"
            textSize = 13f
            setOnClickListener { calibrateEnvironment() }
        }
        root.addView(calibrateBtn)

        // ========== 启动延迟 ==========
        root.addView(makeText("\n启动延迟（开始监听后先忽略多久）", 15, Color.LTGRAY))
        holdoffLabel = makeText("0 分钟", 15, Color.YELLOW)
        root.addView(holdoffLabel)

        val holdoffBar = SeekBar(this).apply {
            max = 30
            progress = prefs.getInt("holdoff", 0)
        }
        holdoffBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("holdoff", progress).apply()
                holdoffLabel.text = "$progress 分钟"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(holdoffBar)
        holdoffLabel.text = "${holdoffBar.progress} 分钟"

        // ========== 静音结束 ==========
        root.addView(makeText("\n安静多久后结束片段", 15, Color.LTGRAY))
        silenceLabel = makeText("4 秒", 15, Color.YELLOW)
        root.addView(silenceLabel)

        val silenceBar = SeekBar(this).apply {
            max = 15
            min = 2
            progress = prefs.getInt("silence", 4)
        }
        silenceBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("silence", progress).apply()
                silenceLabel.text = "$progress 秒"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(silenceBar)
        silenceLabel.text = "${silenceBar.progress} 秒"

        // ========== 单段最长 ==========
        root.addView(makeText("\n单段最长录制时长", 15, Color.LTGRAY))
        maxClipLabel = makeText("30 秒", 15, Color.YELLOW)
        root.addView(maxClipLabel)

        val maxClipBar = SeekBar(this).apply {
            max = 120
            min = 10
            progress = prefs.getInt("max_clip_sec", 30)
        }
        maxClipBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("max_clip_sec", progress).apply()
                maxClipLabel.text = "$progress 秒"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(maxClipBar)
        maxClipLabel.text = "${maxClipBar.progress} 秒"

        // ========== 自动停止 ==========
        root.addView(makeText("\n自动停止监听（省电）", 15, Color.LTGRAY))
        autoStopLabel = makeText("不自动停止", 15, Color.YELLOW)
        root.addView(autoStopLabel)

        val autoStopBar = SeekBar(this).apply {
            max = 12
            progress = prefs.getInt("auto_stop_hours", 0)
        }
        autoStopBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("auto_stop_hours", progress).apply()
                autoStopLabel.text = if (progress == 0) "不自动停止" else "$progress 小时后自动停止"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(autoStopBar)
        autoStopLabel.text = if (autoStopBar.progress == 0) "不自动停止" else "${autoStopBar.progress} 小时后自动停止"

        // ========== 过滤 & 最小片段 ==========
        val filterBox = CheckBox(this).apply {
            text = "过滤低音量 / 短促杂音"
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("filter", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("filter", checked).apply()
            }
        }
        root.addView(filterBox)

        root.addView(makeText("最小有效片段时长", 14, Color.LTGRAY))
        val minClipLabel = makeText("0.8 秒", 14, Color.YELLOW)
        root.addView(minClipLabel)

        val minClipBar = SeekBar(this).apply {
            max = 30
            min = 3
            progress = (prefs.getInt("min_clip_ms", 800) / 100).coerceIn(3, 30)
        }
        minClipBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("min_clip_ms", progress * 100).apply()
                minClipLabel.text = String.format(Locale.US, "%.1f 秒", progress / 10.0)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(minClipBar)
        minClipLabel.text = String.format(Locale.US, "%.1f 秒", minClipBar.progress / 10.0)

        // ========== 启动/停止按钮 ==========
        startBtn = Button(this).apply {
            text = "开始监听"
            setOnClickListener {
                if (hasAudioPermission()) {
                    startRecorderService()
                } else {
                    requestPermissionsCompat()
                }
            }
        }
        root.addView(startBtn)

        stopBtn = Button(this).apply {
            text = "停止监听"
            setOnClickListener {
                stopService(Intent(this@MainActivity, RecorderService::class.java))
                RecorderService.isRunning = false
                Toast.makeText(this@MainActivity, "已停止", Toast.LENGTH_SHORT).show()
                refreshRecordings()
            }
        }
        root.addView(stopBtn)

        // ========== 播放器 ==========
        root.addView(makeText("\n内置播放器", 17, Color.CYAN))
        playerTitle = makeText("未选择录音", 14, Color.WHITE)
        root.addView(playerTitle)

        playerTime = makeText("00:00 / 00:00", 13, Color.LTGRAY)
        root.addView(playerTime)

        playerSeek = SeekBar(this).apply {
            max = 1
            progress = 0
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
                try {
                    player?.seekTo(seekBar?.progress ?: 0)
                } catch (_: Throwable) {
                }
            }
        })
        root.addView(playerSeek)

        val playerRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playPauseBtn = makeRowButton("▶ 播放") { togglePlayPause() }
        val back5Btn = makeRowButton("-5秒") { seekRelative(-5000) }
        val fwd5Btn = makeRowButton("+5秒") { seekRelative(5000) }
        val stopPlayBtn = makeRowButton("停止") { stopPlaybackInternal(); refreshRecordings() }
        playerRow1.addView(playPauseBtn)
        playerRow1.addView(back5Btn)
        playerRow1.addView(fwd5Btn)
        playerRow1.addView(stopPlayBtn)
        root.addView(playerRow1)

        val playerRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
        autoNextBtn = makeRowButton("自动连播：开") {
            autoNext = !autoNext
            autoNextBtn.text = if (autoNext) "自动连播：开" else "自动连播：关"
        }
        playerRow2.addView(speedBtn)
        playerRow2.addView(autoNextBtn)
        root.addView(playerRow2)

        // ========== 录音列表 ==========
        root.addView(makeText("\n录音列表", 17, Color.CYAN))
        listStatsText = makeText("共 0 段", 13, Color.GRAY)
        root.addView(listStatsText)

        val listCtrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filterFavBtn = makeRowButton("显示：全部") {
            showFavoritesOnly = !showFavoritesOnly
            filterFavBtn.text = if (showFavoritesOnly) "显示：仅收藏" else "显示：全部"
            renderList()
        }
        val refreshBtn = makeRowButton("刷新列表") {
            refreshRecordings()
            Toast.makeText(this@MainActivity, "已刷新", Toast.LENGTH_SHORT).show()
        }
        listCtrlRow.addView(filterFavBtn)
        listCtrlRow.addView(refreshBtn)
        root.addView(listCtrlRow)

        recordingsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(recordingsContainer)

        root.addView(
            makeText(
                "\n保存位置：内部存储/Music/SleepTalk/（.wav）\n熄屏提示：电池设为「无限制」并在最近任务加锁。",
                13,
                Color.LTGRAY
            )
        )

        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
            }
        }

        refreshRecordings()
    }

    private fun makeRowButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 12f
            setPadding(4, 8, 4, 8)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
    }

    private fun makeText(text: String, sizeSp: Int, color: Int): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = sizeSp.toFloat()
            setTextColor(color)
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    // ========== 环境音校准 ==========
    private fun calibrateEnvironment() {
        calibrateBtn.isEnabled = false
        calibrateBtn.text = "正在测量 3 秒环境音，请保持安静..."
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
                    try {
                        Thread.sleep(100)
                    } catch (_: Throwable) {
                    }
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
                    max(minBuf, frame * 2 * 4)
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
                    try {
                        rec.stop()
                    } catch (_: Throwable) {
                    }
                    rec.release()
                }
            }

            runOnUiThread {
                calibrateBtn.isEnabled = true
                calibrateBtn.text = "测 3 秒环境音并自动设定灵敏度"
                if (samples == 0) {
                    Toast.makeText(this, "测量失败，请检查麦克风权限", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val avg = (sum / samples).toInt()
                val targetThreshold = max(350, max(avg * 3, maxRms * 2 + 200))
                val sens = thresholdToSensitivity(targetThreshold).coerceIn(20, 90)
                sensBar.progress = sens
                val th = sensitivityToThreshold(sens)
                Toast.makeText(this, "环境均值 $avg，已设为灵敏度 $sens（阈值 $th）", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    // ========== 刷新录音列表 ==========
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
                    if (dur <= 0 && size > 44) {
                        dur = ((size - 44) / 32.0).toLong()
                    }
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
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
                    items.add(
                        AudioItem(
                            key,
                            null,
                            f.absolutePath,
                            f.name,
                            f.lastModified(),
                            dur,
                            size,
                            favorites.contains(key)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }

        items.sortByDescending { it.timeMs }
        allItems = items
        renderList()
    }

    private fun renderList() {
        displayedItems = if (showFavoritesOnly) {
            allItems.filter { it.isFavorite }
        } else {
            allItems
        }

        val totalDur = allItems.sumOf { it.durationMs }
        listStatsText.text = "共 ${allItems.size} 段，总时长 ${fmtTime(totalDur)}（当前显示 ${displayedItems.size} 段）"

        recordingsContainer.removeAllViews()

        if (displayedItems.isEmpty()) {
            recordingsContainer.addView(
                makeText("还没有符合条件的录音。", 14, Color.GRAY)
            )
            return
        }

        for (item in displayedItems.take(100)) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(12, 16, 12, 16)
                setBackgroundColor(Color.parseColor("#12303D"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 8, 0, 8)
                }
            }

            val isCurrent = currentItem?.key == item.key
            val status = when {
                isCurrent && isPlaying -> "▶ 正在播放"
                isCurrent -> "⏸ 已暂停"
                item.isFavorite -> "★ 已收藏"
                else -> ""
            }

            card.addView(
                makeText(
                    "${fmtDate(item.timeMs)} | ${fmtTime(item.durationMs)} | ${fmtSize(item.sizeBytes)} $status",
                    12,
                    if (isCurrent) Color.YELLOW else Color.LTGRAY
                )
            )
            card.addView(makeText(item.name, 14, Color.WHITE))

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(makeRowButton(if (isCurrent && isPlaying) "⏸ 暂停" else "▶ 播放") {
                playItem(item)
            })
            row.addView(makeRowButton(if (item.isFavorite) "★ 取消收藏" else "☆ 收藏") {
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

    // ========== 播放控制 ==========
    private fun playItem(item: AudioItem) {
        if (currentItem?.key == item.key && player != null) {
            togglePlayPause()
            return
        }

        stopPlaybackInternal()

        try {
            val p = MediaPlayer()
            if (item.uri != null) {
                p.setDataSource(this, item.uri)
            } else if (item.path != null) {
                p.setDataSource(item.path)
            } else {
                return
            }

            p.prepare()
            p.setOnCompletionListener {
                if (autoNext) {
                    playNext()
                } else {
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
        if (next != null) {
            playItem(next)
        } else {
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
            val target = (p.currentPosition + deltaMs).coerceIn(0, max(0, dur))
            p.seekTo(target)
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
        try {
            player?.stop()
        } catch (_: Throwable) {
        }
        try {
            player?.release()
        } catch (_: Throwable) {
        }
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

    // ========== 收藏 / 删除 / 分享 ==========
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
        if (currentItem?.key == item.key) {
            stopPlaybackInternal()
        }
        try {
            if (item.uri != null) {
                contentResolver.delete(item.uri, null, null)
            } else if (item.path != null) {
                File(item.path).delete()
            }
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
            Toast.makeText(this, "内部存储文件不支持直接分享，请在文件管理中查看", Toast.LENGTH_SHORT).show()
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

    // ========== 权限与监听 ==========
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
        val intent = Intent(this, RecorderService::class.java)
        startForegroundService(intent)
        Toast.makeText(this, "开始监听，可直接熄屏", Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            if (hasAudioPermission()) {
                startRecorderService()
            } else {
                Toast.makeText(this, "必须授予麦克风权限", Toast.LENGTH_LONG).show()
            }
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

    // ========== 工具函数 ==========
    private fun fmtTime(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val m = totalSec / 60
        val s = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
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
}.exists()) {
                val files = dir.listFiles { f ->
                    f.isFile && f.name.endsWith(".wav", ignoreCase = true)
                }?.sortedByDescending { it.lastModified() } ?: emptyList()

                for (f in files) {
                    if (items.size >= 100) break
                    items.add(
                        AudioItem(
                            "file:${f.absolutePath}",
                            null,
                            f.absolutePath,
                            f.name,
                            f.lastModified()
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }

        items.sortByDescending { it.time }

        if (items.isEmpty()) {
            recordingsContainer.addView(
                makeText("还没有录音。点上方“开始监听”录一段试试。", 14, Color.GRAY)
            )
            return
        }

        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        for (item in items.take(50)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 16, 0, 16)
            }

            val info = makeText(
                "${fmt.format(Date(item.time))}\n${item.name}",
                14,
                Color.WHITE
            )
            info.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            row.addView(info)

            val btn = Button(this).apply {
                text = "▶ 播放"
                textSize = 13f
                setOnClickListener {
                    togglePlay(item, this)
                }
            }
            row.addView(btn)
            recordingsContainer.addView(row)
        }
    }

    private fun togglePlay(item: AudioItem, btn: Button) {
        if (playingKey == item.key) {
            stopPlayback()
            return
        }

        stopPlayback()

        try {
            val player = MediaPlayer()
            if (item.uri != null) {
                player.setDataSource(this, item.uri)
            } else if (item.path != null) {
                player.setDataSource(item.path)
            } else {
                return
            }

            player.prepare()
            player.setOnCompletionListener {
                stopPlayback()
            }
            player.start()

            mediaPlayer = player
            playingKey = item.key
            playingButton = btn
            btn.text = "■ 停止"
            Toast.makeText(this, "正在播放：${item.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            stopPlayback()
            Toast.makeText(this, "播放失败：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopPlayback() {
        try {
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Throwable) {
        }
        mediaPlayer = null
        playingKey = null
        playingButton?.text = "▶ 播放"
        playingButton = null
    }

    private fun makeText(text: String, sizeSp: Int, color: Int): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = sizeSp.toFloat()
            setTextColor(color)
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun updateThresholdPreview(sens: Int) {
        val th = sensitivityToThreshold(sens)
        thresholdText.text = "触发阈值：$th（安静房间 RMS 通常 < 200，正常说话约 1000~5000）"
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
        stopPlayback()
        val intent = Intent(this, RecorderService::class.java)
        startForegroundService(intent)
        Toast.makeText(this, "开始监听，可直接熄屏", Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            if (hasAudioPermission()) {
                startRecorderService()
            } else {
                Toast.makeText(this, "必须授予麦克风权限", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRecordings()
        handler.post(updater)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(updater)
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }

    companion object {
        fun sensitivityToThreshold(sens: Int): Int {
            val s = sens.coerceIn(0, 100)
            val factor = (100 - s) / 100.0
            return (12000.0 * factor * factor + 150.0).toInt()
        }
    }
}
