package com.local.sleeptalk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

class RecorderService : Service(), SharedPreferences.OnSharedPreferenceChangeListener {

    private var running = false
    private var audioRecord: AudioRecord? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var worker: Thread? = null
    private var lastGuardCheck = 0L

    @Volatile private var sens = 60
    @Volatile private var holdoffMin = 0
    @Volatile private var silenceSec = 4
    @Volatile private var minClipMs = 800L
    @Volatile private var maxClipSec = 30
    @Volatile private var autoStopHours = 0
    @Volatile private var doFilter = true

    // 新增可调项
    @Volatile private var sampleRate = 16000
    @Volatile private var preRollSec = 3
    @Volatile private var postRollSec = 1
    @Volatile private var minEventMs = 120
    @Volatile private var voiceOnly = false
    @Volatile private var adaptiveFloor = true
    @Volatile private var trimSilence = true
    @Volatile private var audioSource = MediaRecorder.AudioSource.MIC
    @Volatile private var batteryMinPct = 0
    @Volatile private var storageMinMb = 200
    @Volatile private var noiseFloorF = 120f

    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        loadPrefs()
        prefs.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        loadPrefs()
    }

    private fun loadPrefs() {
        sens = prefs.getInt("sens", 60)
        holdoffMin = prefs.getInt("holdoff", 0)
        silenceSec = prefs.getInt("silence", 4)
        minClipMs = prefs.getInt("min_clip_ms", 800).toLong()
        maxClipSec = prefs.getInt("max_clip_sec", 30)
        autoStopHours = prefs.getInt("auto_stop_hours", 0)
        doFilter = prefs.getBoolean("filter", true)

        val q = prefs.getInt("rec_quality", 0)
        sampleRate = when (q) {
            1 -> 12000
            2 -> 8000
            else -> 16000
        }
        preRollSec = prefs.getInt("pre_roll_sec", 3).coerceIn(1, 10)
        postRollSec = prefs.getInt("post_roll_sec", 1).coerceIn(0, 3)
        minEventMs = prefs.getInt("min_event_ms", 120).coerceIn(0, 2000)
        voiceOnly = prefs.getBoolean("voice_only", false)
        adaptiveFloor = prefs.getBoolean("adaptive_floor", true)
        trimSilence = prefs.getBoolean("trim_head_tail", true)
        val src = prefs.getInt("audio_source", 1)
        audioSource = when (src) {
            6 -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            9 -> MediaRecorder.AudioSource.UNPROCESSED
            else -> MediaRecorder.AudioSource.MIC
        }
        batteryMinPct = prefs.getInt("battery_min_pct", 0).coerceIn(0, 30)
        storageMinMb = prefs.getInt("storage_min_mb", 200).coerceIn(0, 4000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                if (running) {
                    isPaused = true
                    updateNotif("已暂停监听，点「继续」恢复")
                }
                return START_STICKY
            }
            ACTION_RESUME -> {
                if (running) {
                    isPaused = false
                    updateNotif("正在监听梦话...")
                }
                return START_STICKY
            }
        }

        startForegroundCompat(buildNotif("正在监听梦话..."))

        if (!running) {
            loadPrefs()
            running = true
            isRunning = true
            isPaused = false
            recordCount = 0
            listeningStartMs = SystemClock.elapsedRealtime()
            noiseFloorF = 120f

            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SleepTalkLite::Audio").apply {
                setReferenceCounted(false)
                acquire()
            }

            worker = Thread { recordLoop() }.also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        isRunning = false
        isPaused = false
        try { prefs.unregisterOnSharedPreferenceChangeListener(this) } catch (_: Throwable) {}
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null
        try { worker?.join(1000) } catch (_: Throwable) {}
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
        super.onDestroy()
    }

    // ================= 阈值 =================
    private fun baseStartThreshold(): Int = MainActivity.sensitivityToThreshold(sens)

    /** 启动阈值：自适应底噪 + 灵敏度，两者取高 */
    private fun effectiveStartThreshold(): Int {
        val base = baseStartThreshold()
        if (!adaptiveFloor) return base
        val adaptive = (noiseFloorF * 2.4f).toInt()
        return max(base, adaptive).coerceIn(120, 12000)
    }

    /** 停止阈值：更低（双阈值迟滞），避免临界抖动 */
    private fun stopThresholdOf(startTh: Int): Int = max(80, (startTh * 0.55f).toInt())

    private fun batteryPercent(): Int {
        return try {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (_: Throwable) {
            -1
        }
    }

    @Suppress("DEPRECATION")
    private fun freeStorageMb(): Long {
        return try {
            val st = StatFs(Environment.getDataDirectory().absolutePath)
            st.availableBytes / (1024L * 1024L)
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
    }

    // ================= 录音主循环 =================
    private fun recordLoop() {
        val sr = sampleRate
        val frame = if (sr <= 8000) 512 else 1024
        val frameMs = frame * 1000L / sr

        val minBuf = AudioRecord.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        val recorder = try {
            AudioRecord(
                audioSource,
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, frame * 16)
            )
        } catch (_: Throwable) {
            null
        }
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder?.release() } catch (_: Throwable) {}
            // 回退标准 MIC 再试一次
            val fallback = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, frame * 16)
                )
            } catch (_: Throwable) {
                null
            }
            if (fallback == null || fallback.state != AudioRecord.STATE_INITIALIZED) {
                try { fallback?.release() } catch (_: Throwable) {}
                stopSelf()
                return
            }
            recordWith(fallback, sr, frame, frameMs)
            return
        }
        recordWith(recorder, sr, frame, frameMs)
    }

    private fun recordWith(recorder: AudioRecord, sr: Int, frame: Int, frameMs: Long) {
        audioRecord = recorder
        try {
            recorder.startRecording()
        } catch (_: Throwable) {
            try { recorder.release() } catch (_: Throwable) {}
            stopSelf()
            return
        }

        val shortBuf = ShortArray(frame)
        val preRoll = ArrayDeque<ByteArray>()
        val maxPreRoll = ((preRollSec * 1000L / frameMs).toInt()).coerceAtLeast(1)
        val startTime = SystemClock.elapsedRealtime()
        lastGuardCheck = startTime

        var out: FileOutputStream? = null
        var tmpFile: File? = null
        var clipStart = 0L
        var lastLoud = 0L
        var clipBytes = 0L
        var peakRms = 0
        var loudMs = 0L
        var loudCount = 0
        var noiseFloorLocal = noiseFloorF

        fun finishClip() {
            val o = out ?: return
            out = null
            try {
                o.flush()
                o.close()
            } catch (_: Throwable) {}

            val f = tmpFile
            tmpFile = null
            if (f != null && f.exists()) {
                var target: File? = f
                try {
                    val startThNow = effectiveStartThreshold()
                    val rawDataLen = (f.length() - 44L).coerceAtLeast(0L)
                    var durationMs = rawDataLen * 1000L / (sr * 2L)
                    if (trimSilence) {
                        val tr = trimClip(f, sr, startThNow)
                        if (tr != null && tr.length() > 44L) target = tr
                    }
                    val dataLen = ((target ?: f).length() - 44L).coerceAtLeast(0L)
                    durationMs = dataLen * 1000L / (sr * 2L)

                    val keep = if (doFilter) {
                        peakRms >= startThNow && durationMs >= minClipMs
                    } else {
                        durationMs >= 300L
                    }

                    if (keep && target != null) {
                        patchHeader(target, sr, dataLen.toInt())
                        val savedName = saveWav(target)
                        if (savedName != null) {
                            recordCount++
                            rememberStats(savedName, sr, target, startThNow, peakRms)
                            updateNotif("监听中 | 已保存 $recordCount 段")
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    if (target != null && target != f) {
                        try { target.delete() } catch (_: Throwable) {}
                    }
                }
                try { f.delete() } catch (_: Throwable) {}
            }
            clipBytes = 0
            peakRms = 0
        }

        try {
            while (running) {
                val n = recorder.read(shortBuf, 0, frame)
                if (n <= 0) continue

                val now = SystemClock.elapsedRealtime()
                if (autoStopHours > 0 && now - startTime >= autoStopHours * 3600_000L) {
                    finishClip()
                    stopSelf()
                    break
                }

                // 低电量 / 存储不足保护（每 20 秒检查一次）
                if (now - lastGuardCheck >= 20_000L) {
                    lastGuardCheck = now
                    if (batteryMinPct > 0) {
                        val pct = batteryPercent()
                        if (pct in 1..batteryMinPct) {
                            finishClip()
                            notifyStopped("电量只剩 $pct%，已自动停止监听")
                            stopSelf()
                            break
                        }
                    }
                    if (storageMinMb > 0 && freeStorageMb() < storageMinMb) {
                        finishClip()
                        notifyStopped("手机剩余空间不足，已自动停止监听")
                        stopSelf()
                        break
                    }
                }

                var sumSq = 0.0
                val bytes = ByteArray(n * 2)
                var j = 0
                for (i in 0 until n) {
                    val s = shortBuf[i].toInt()
                    sumSq += (s * s).toDouble()
                    bytes[j++] = (s and 0xFF).toByte()
                    bytes[j++] = ((s shr 8) and 0xFF).toByte()
                }

                val rms = sqrt(sumSq / n).toInt()
                currentRms = rms

                // 暂停中：丢弃音频，收尾当前片段
                if (isPaused) {
                    currentRms = 0
                    finishClip()
                    loudMs = 0
                    loudCount = 0
                    continue
                }

                val startTh = effectiveStartThreshold()
                val stopTh = stopThresholdOf(startTh)
                val aboveStart = rms >= startTh
                val aboveStop = rms >= stopTh

                // 自适应底噪：安静时缓慢学习
                if (!aboveStart) {
                    noiseFloorLocal = noiseFloorLocal * 0.992f + rms * 0.008f
                    noiseFloorF = noiseFloorLocal
                }

                if (aboveStart) {
                    loudCount++
                    loudMs += frameMs
                } else {
                    loudCount = 0
                    loudMs = 0
                }

                if (now < startTime + holdoffMin * 60_000L) {
                    preRoll.addLast(bytes)
                    while (preRoll.size > maxPreRoll) preRoll.removeFirst()
                    continue
                }

                val needSustainedMs = if (voiceOnly) max(minEventMs, 350) else minEventMs
                val needFrames = if (doFilter) 2 else 1

                if (out == null) {
                    if (aboveStart && loudCount >= needFrames && loudMs >= needSustainedMs) {
                        val tf = File(cacheDir, "clip_tmp.wav")
                        val o = FileOutputStream(tf)
                        o.write(ByteArray(44))

                        tmpFile = tf
                        out = o
                        clipStart = now
                        lastLoud = now
                        clipBytes = 0
                        peakRms = rms

                        for (fr in preRoll) {
                            o.write(fr)
                            clipBytes += fr.size
                        }
                        o.write(bytes)
                        clipBytes += bytes.size
                    }
                } else {
                    val o = out!!
                    o.write(bytes)
                    clipBytes += bytes.size
                    if (rms > peakRms) peakRms = rms
                    if (aboveStop) lastLoud = now

                    val silenceEndMs = silenceSec * 1000L + postRollSec * 1000L
                    if (now - lastLoud >= silenceEndMs || now - clipStart >= maxClipSec * 1000L) {
                        finishClip()
                    }
                }

                preRoll.addLast(bytes)
                while (preRoll.size > maxPreRoll) preRoll.removeFirst()
            }
        } catch (_: Throwable) {
        } finally {
            finishClip()
            try { recorder.stop() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
            audioRecord = null
        }
    }

    // ================= 片段分析 / 裁头尾 / 标签 =================
    private class ClipStats {
        var peakSample = 0
        var zcr = 0f
        var firstLoud = -1
        var lastLoud = -1
        var totalSamples = 0
    }

    private fun readClipShorts(f: File): ShortArray? {
        return try {
            val dataLen = (f.length() - 44L).toInt()
            if (dataLen < 4) return null
            val n = dataLen / 2
            val data = ByteArray(n * 2)
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(44)
                raf.readFully(data)
            }
            val out = ShortArray(n)
            var i = 0
            while (i < n) {
                out[i] = ((data[i * 2].toInt() and 0xFF) or (data[i * 2 + 1].toInt() shl 8)).toShort()
                i++
            }
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun analyzeClip(f: File, sr: Int, startTh: Int): ClipStats? {
        val buf = readClipShorts(f) ?: return null
        val n = buf.size
        if (n <= 0) return null
        val st = ClipStats()
        st.totalSamples = n
        val win = (sr / 50).coerceAtLeast(16)
        val loudLevel = max(220, (startTh * 0.45f).toInt())
        var prev = 0
        var zc = 0
        var idx = 0
        while (idx < n) {
            var wmax = 0
            val end = minOf(n, idx + win)
            var j = idx
            while (j < end) {
                val s = buf[j].toInt()
                val a = if (s < 0) -s else s
                if (a > wmax) wmax = a
                if (a > st.peakSample) st.peakSample = a
                if ((s >= 0 && prev < 0) || (s < 0 && prev >= 0)) zc++
                prev = s
                j++
            }
            if (wmax >= loudLevel) {
                if (st.firstLoud < 0) st.firstLoud = idx
                st.lastLoud = end
            }
            idx = end
        }
        st.zcr = zc.toFloat() / n
        return st
    }

    /** 截掉前后静音，返回裁剪后的新文件；不需要裁剪返回 null */
    private fun trimClip(f: File, sr: Int, startTh: Int): File? {
        val st = analyzeClip(f, sr, startTh) ?: return null
        val buf = readClipShorts(f) ?: return null
        val n = buf.size
        if (n <= 0 || st.firstLoud < 0 || st.lastLoud <= st.firstLoud) return null
        val pad = (sr * 0.25f).toInt()
        val from = (st.firstLoud - pad).coerceAtLeast(0)
        val to = (st.lastLoud + pad).coerceAtMost(n)
        if (from <= 0 && to >= n) return null
        if (to - from < sr / 4) return null

        val outFile = File(f.parentFile, "clip_trim.wav")
        try {
            FileOutputStream(outFile).use { o ->
                o.write(ByteArray(44))
                val chunkFrames = 8192
                var pos = from
                while (pos < to) {
                    val cnt = minOf(chunkFrames, to - pos)
                    o.write(shortArrayToBytes(buf, pos, cnt))
                    pos += cnt
                }
            }
            return outFile
        } catch (_: Throwable) {
            try { outFile.delete() } catch (_: Throwable) {}
            return null
        }
    }

    private fun shortArrayToBytes(buf: ShortArray, from: Int, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        var i = 0
        while (i < count) {
            val s = buf[from + i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
            i++
        }
        return out
    }

    private fun rememberStats(name: String, sr: Int, file: File, startTh: Int, peak: Int) {
        try {
            val st = analyzeClip(file, sr, startTh) ?: return
            val durationMs = (file.length() - 44L) * 1000L / (sr * 2L)
            val tag = classifyClip(durationMs, st.zcr, peak, startTh)
            prefs.edit()
                .putInt("peak_$name", peak)
                .putInt("tag_$name", tag)
                .apply()
        } catch (_: Throwable) {}
    }

    /** 粗分类：1 疑似梦话 / 2 疑似鼾声 / 3 环境噪音 / 4 翻身杂音 */
    private fun classifyClip(durationMs: Long, zcr: Float, peak: Int, startTh: Int): Int {
        if (durationMs < 900L) return 4
        if (zcr < 0.035f && durationMs >= 2000L) return 2
        if (peak < startTh * 1.25f) return 3
        return 1
    }

    private fun patchHeader(file: File, sampleRate: Int, dataLen: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(buildWavHeader(sampleRate, dataLen.toLong()))
        }
    }

    private fun saveWav(tmp: File): String? {
        val name = "sleep_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".wav"

        return try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/SleepTalk")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
            }

            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(tmp).use { input -> input.copyTo(out) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                }
                name
            } else {
                if (fallbackSave(tmp, name)) name else null
            }
        } catch (_: Throwable) {
            if (fallbackSave(tmp, name)) name else null
        }
    }

    private fun fallbackSave(tmp: File, name: String): Boolean {
        return try {
            val dir = getExternalFilesDir("Recordings") ?: filesDir
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, name)
            FileInputStream(tmp).use { input ->
                FileOutputStream(dest).use { out -> input.copyTo(out) }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun buildWavHeader(sampleRate: Int, dataLen: Long): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val chunkSize = 36 + dataLen

        val header = ByteArray(44)

        fun putStr(offset: Int, s: String) {
            for (i in s.indices) header[offset + i] = s[i].code.toByte()
        }

        fun putIntLE(offset: Int, v: Int) {
            header[offset] = (v and 0xFF).toByte()
            header[offset + 1] = ((v shr 8) and 0xFF).toByte()
            header[offset + 2] = ((v shr 16) and 0xFF).toByte()
            header[offset + 3] = ((v shr 24) and 0xFF).toByte()
        }

        fun putShortLE(offset: Int, v: Int) {
            header[offset] = (v and 0xFF).toByte()
            header[offset + 1] = ((v shr 8) and 0xFF).toByte()
        }

        putStr(0, "RIFF")
        putIntLE(4, chunkSize.toInt())
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putIntLE(16, 16)
        putShortLE(20, 1)
        putShortLE(22, channels)
        putIntLE(24, sampleRate)
        putIntLE(28, byteRate)
        putShortLE(32, blockAlign)
        putShortLE(34, bitsPerSample)
        putStr(36, "data")
        putIntLE(40, dataLen.toInt())
        return header
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "梦话监听",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotif(text: String): Notification {
        val stopIntent = Intent(this, RecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, RecorderService::class.java).apply {
            action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        }
        val pausePi = PendingIntent.getService(
            this,
            4,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("play_latest", true)
        }
        val openPi = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val listenPi = PendingIntent.getActivity(
            this,
            3,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("睡眠录音 Lite · 已录 $recordCount 段")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .addAction(0, if (isPaused) "继续" else "暂停", pausePi)
            .addAction(0, "试听最近一段", listenPi)
            .addAction(0, "停止", stopPi)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotif(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotif(text))
        } catch (_: Throwable) {}
    }

    private fun notifyStopped(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val n = Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("睡眠录音已停止")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIF_ID + 1, n)
        } catch (_: Throwable) {}
    }

    companion object {
        const val CHANNEL_ID = "sleep_listen_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.local.sleeptalk.STOP"
        const val ACTION_PAUSE = "com.local.sleeptalk.PAUSE"
        const val ACTION_RESUME = "com.local.sleeptalk.RESUME"

        @Volatile var isRunning = false
        @Volatile var isPaused = false
        @Volatile var currentRms = 0
        @Volatile var recordCount = 0
        @Volatile var listeningStartMs = 0L
    }
}
