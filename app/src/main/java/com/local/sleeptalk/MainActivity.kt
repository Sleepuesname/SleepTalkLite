package com.local.sleeptalk

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var volumeText: TextView
    private lateinit var thresholdText: TextView
    private lateinit var sensitivityLabel: TextView
    private lateinit var holdoffLabel: TextView
    private lateinit var silenceLabel: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var recordingsContainer: LinearLayout

    private var mediaPlayer: MediaPlayer? = null
    private var playingButton: Button? = null
    private var playingKey: String? = null
    private var lastKnownCount = -1

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    private data class AudioItem(
        val key: String,
        val uri: Uri?,
        val path: String?,
        val name: String,
        val time: Long
    )

    private val updater = object : Runnable {
        override fun run() {
            val rms = RecorderService.currentRms
            val running = RecorderService.isRunning
            val count = RecorderService.recordCount

            statusText.text = if (running) {
                "状态：监听中（本次已保存 $count 段）"
            } else {
                "状态：未监听"
            }
            volumeText.text = "实时音量 RMS：$rms"

            if (count != lastKnownCount) {
                lastKnownCount = count
                if (count > 0) {
                    refreshRecordings()
                }
            }

            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1D26"))
            setPadding(48, 64, 48, 64)
        }

        val scroll = ScrollView(this)
        scroll.addView(root)

        statusText = makeText("状态：未监听", 18, Color.CYAN)
        volumeText = makeText("实时音量 RMS：0", 16, Color.WHITE)
        root.addView(statusText)
        root.addView(volumeText)

        root.addView(makeText("\n灵敏度（越大越容易触发）", 16, Color.LTGRAY))
        sensitivityLabel = makeText("62", 16, Color.YELLOW)
        root.addView(sensitivityLabel)

        val sensBar = SeekBar(this).apply {
            max = 100
            progress = prefs.getInt("sens", 60)
        }
        sensBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.edit().putInt("sens", progress).apply()
                sensitivityLabel.text = "当前灵敏度：$progress"
                updateThresholdPreview(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(sensBar)

        thresholdText = makeText("", 14, Color.GRAY)
        root.addView(thresholdText)
        updateThresholdPreview(sensBar.progress)

        root.addView(makeText("\n启动延迟（分钟）", 16, Color.LTGRAY))
        holdoffLabel = makeText("0 分钟", 16, Color.YELLOW)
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

        root.addView(makeText("\n静音多久后结束片段（秒）", 16, Color.LTGRAY))
        silenceLabel = makeText("4 秒", 16, Color.YELLOW)
        root.addView(silenceLabel)

        val silenceBar = SeekBar(this).apply {
            max = 10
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

        val filterBox = CheckBox(this).apply {
            text = "过滤低音量 / 短促杂音"
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("filter", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("filter", checked).apply()
            }
        }
        root.addView(filterBox)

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

        root.addView(makeText("\n录音列表（点播放即可听）", 17, Color.CYAN))

        val refreshBtn = Button(this).apply {
            text = "刷新录音列表"
            setOnClickListener {
                refreshRecordings()
                Toast.makeText(this@MainActivity, "已刷新", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(refreshBtn)

        recordingsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(recordingsContainer)

        val info = makeText(
            "\n录音保存位置：\n内部存储/Music/SleepTalk/（.wav）\n\n熄屏提示：\n请把本应用电池设为「无限制」并在最近任务里加锁。",
            14,
            Color.LTGRAY
        )
        root.addView(info)

        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 102)
            }
        }

        refreshRecordings()
    }

    private fun refreshRecordings() {
        recordingsContainer.removeAllViews()
        val items = mutableListOf<AudioItem>()

        try {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DATE_ADDED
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

                while (cursor.moveToNext() && items.size < 100) {
                    val id = cursor.getLong(idIdx)
                    val name = cursor.getString(nameIdx) ?: "sleep_$id.wav"
                    val dateMs = cursor.getLong(dateIdx) * 1000L
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    items.add(AudioItem("uri:$id", uri, null, name, dateMs))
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
