package com.local.sleeptalk

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var volumeText: TextView
    private lateinit var thresholdText: TextView
    private lateinit var sensitivityLabel: TextView
    private lateinit var holdoffLabel: TextView
    private lateinit var silenceLabel: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    private val updater = object : Runnable {
        override fun run() {
            val rms = RecorderService.currentRms
            val running = RecorderService.isRunning
            val count = RecorderService.recordCount

            statusText.text = if (running) {
                "状态：监听中（已保存 $count 段）"
            } else {
                "状态：未监听"
            }
            volumeText.text = "实时音量 RMS：$rms"
            handler.postDelayed(this, 400)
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
            }
        }
        root.addView(stopBtn)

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
        handler.post(updater)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(updater)
    }

    companion object {
        fun sensitivityToThreshold(sens: Int): Int {
            val s = sens.coerceIn(0, 100)
            val factor = (100 - s) / 100.0
            return (12000.0 * factor * factor + 150.0).toInt()
        }
    }
}
