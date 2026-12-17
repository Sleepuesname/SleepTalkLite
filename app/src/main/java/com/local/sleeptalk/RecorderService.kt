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
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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

    @Volatile private var cfgSensitivity = 60
    @Volatile private var cfgHoldoffMin = 0
    @Volatile private var cfgSilenceSec = 4
    @Volatile private var cfgMinClipMs = 800L
    @Volatile private var cfgMaxClipSec = 30
    @Volatile private var cfgAutoStopHours = 0
    @Volatile private var cfgFilter = true

    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        loadConfig()
        prefs.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        loadConfig()
    }

    private fun loadConfig() {
        cfgSensitivity = prefs.getInt("sens", 60)
        cfgHoldoffMin = prefs.getInt("holdoff", 0)
        cfgSilenceSec = prefs.getInt("silence", 4)
        cfgMinClipMs = prefs.getInt("min_clip_ms", 800).toLong()
        cfgMaxClipSec = prefs.getInt("max_clip_sec", 30)
        cfgAutoStopHours = prefs.getInt("auto_stop_hours", 0)
        cfgFilter = prefs.getBoolean("filter", true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat(buildNotification("正在监听梦话..."))

        if (!running) {
            loadConfig()
            running = true
            isRunning = true
            recordCount = 0
            listeningStartMs = SystemClock.elapsedRealtime()
            acquireWakeLock()
            worker = Thread { recordLoop() }.apply {
                name = "SleepTalkAudioThread"
                start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        isRunning = false
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
        } catch (_: Throwable) {
        }
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }
        audioRecord?.release()
        audioRecord = null
        worker?.join(1000)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SleepTalkLite::Audio").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun recordLoop() {
        val sampleRate = 16000
        val frameSamples = 1024
        val frameMs = frameSamples * 1000L / sampleRate

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = max(minBuf, frameSamples * 2 * 8)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (_: Throwable) {
            stopSelf()
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            stopSelf()
            return
        }

        audioRecord = recorder
        recorder.startRecording()

        val shortBuf = ShortArray(frameSamples)
        val preRollSec = 3
        val maxPreRollFrames = (preRollSec * 1000L / frameMs).toInt()
        val preRoll = ArrayDeque<ByteArray>()

        val listeningStart = SystemClock.elapsedRealtime()

        var clipOut: FileOutputStream? = null
        var clipTmpFile: File? = null
        var clipStartMs = 0L
        var lastLoudMs = 0L
        var clipBytes = 0L
        var clipPeakRms = 0
        var consecutiveLoud = 0

        fun finishClip() {
            val out = clipOut ?: return
            clipOut = null
            try {
                out.flush()
                out.close()
            } catch (_: Throwable) {
            }

            val tmp = clipTmpFile
            clipTmpFile = null
            if (tmp == null || !tmp.exists()) return

            val durationMs = clipBytes * 1000L / (sampleRate * 2L)
            val thresholdNow = MainActivity.sensitivityToThreshold(cfgSensitivity)

            val keep = if (cfgFilter) {
                clipPeakRms >= thresholdNow && durationMs >= cfgMinClipMs
            } else {
                durationMs >= 300L
            }

            if (keep) {
                val saved = saveWavToMediaStore(tmp, sampleRate, clipBytes)
                if (saved) {
                    recordCount++
                    updateNotification("监听中 | 已保存 $recordCount 段")
                }
            }
            tmp.delete()
            clipBytes = 0
            clipPeakRms = 0
            consecutiveLoud = 0
        }

        try {
            while (running) {
                val n = recorder.read(shortBuf, 0, frameSamples)
                if (n <= 0) continue

                val now = SystemClock.elapsedRealtime()

                if (cfgAutoStopHours > 0 && now - listeningStart >= cfgAutoStopHours * 3600_000L) {
                    finishClip()
                    stopSelf()
                    break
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

                val thresholdNow = MainActivity.sensitivityToThreshold(cfgSensitivity)
                val above = rms >= thresholdNow

                if (above) {
                    consecutiveLoud++
                    lastLoudMs = now
                } else {
                    consecutiveLoud = 0
                }

                if (now < listeningStart + cfgHoldoffMin * 60_000L) {
                    pushPreRoll(preRoll, bytes, maxPreRollFrames)
                    continue
                }

                val needLoud = if (cfgFilter) 2 else 1

                if (clipOut == null) {
                    if (above && consecutiveLoud >= needLoud) {
                        val tmp = File(cacheDir, "clip_tmp.pcm")
                        val out = FileOutputStream(tmp)
                        clipTmpFile = tmp
                        clipOut = out
                        clipStartMs = now
                        lastLoudMs = now
                        clipBytes = 0
                        clipPeakRms = rms

                        for (frame in preRoll) {
                            out.write(frame)
                            clipBytes += frame.size
                        }
                        out.write(bytes)
                        clipBytes += bytes.size
                    }
                } else {
                    val out = clipOut!!
                    out.write(bytes)
                    clipBytes += bytes.size
                    if (rms > clipPeakRms) clipPeakRms = rms

                    val silentFor = now - lastLoudMs
                    val totalFor = now - clipStartMs
                    val silenceMs = cfgSilenceSec * 1000L
                    val maxClipMs = cfgMaxClipSec * 1000L

                    if (silentFor >= silenceMs || totalFor >= maxClipMs) {
                        finishClip()
                    }
                }

                pushPreRoll(preRoll, bytes, maxPreRollFrames)
            }
        } catch (_: Throwable) {
        } finally {
            finishClip()
            try {
                recorder.stop()
            } catch (_: Throwable) {
            }
            recorder.release()
            audioRecord = null
        }
    }

    private fun pushPreRoll(q: ArrayDeque<ByteArray>, bytes: ByteArray, maxFrames: Int) {
        q.addLast(bytes)
        while (q.size > maxFrames) {
            q.removeFirst()
        }
    }

    private fun saveWavToMediaStore(tmpPcm: File, sampleRate: Int, dataLen: Long): Boolean {
        val timeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "sleep_$timeStr.wav"

        return try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/SleepTalk")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
            }

            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(buildWavHeader(sampleRate, dataLen))
                    FileInputStream(tmpPcm).use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                }
                true
            } else {
                fallbackSave(tmpPcm, fileName, sampleRate, dataLen)
            }
        } catch (_: Throwable) {
            fallbackSave(tmpPcm, fileName, sampleRate, dataLen)
        }
    }

    private fun fallbackSave(tmpPcm: File, fileName: String, sampleRate: Int, dataLen: Long): Boolean {
        return try {
            val dir = getExternalFilesDir("Recordings") ?: filesDir
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { out ->
                out.write(buildWavHeader(sampleRate, dataLen))
                FileInputStream(tmpPcm).use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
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

    private fun createNotificationChannel() {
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

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, RecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("睡眠录音 Lite")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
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

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "sleep_listen_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.local.sleeptalk.STOP"

        @Volatile var isRunning = false
        @Volatile var currentRms = 0
        @Volatile var recordCount = 0
        @Volatile var listeningStartMs = 0L
    }
}       return try {
            val dir = getExternalFilesDir("Recordings") ?: filesDir
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { out ->
                out.write(buildWavHeader(sampleRate, dataLen))
                FileInputStream(tmpPcm).use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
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

    private fun createNotificationChannel() {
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

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, RecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("睡眠录音 Lite")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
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

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "sleep_listen_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.local.sleeptalk.STOP"

        @Volatile var isRunning = false
        @Volatile var currentRms = 0
        @Volatile var recordCount = 0
    }
}
