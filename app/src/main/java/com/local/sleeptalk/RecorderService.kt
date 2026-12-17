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

    @Volatile private var sens = 60
    @Volatile private var holdoffMin = 0
    @Volatile private var silenceSec = 4
    @Volatile private var minClipMs = 800L
    @Volatile private var maxClipSec = 30
    @Volatile private var autoStopHours = 0
    @Volatile private var doFilter = true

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat(buildNotif("正在监听梦话..."))

        if (!running) {
            loadPrefs()
            running = true
            isRunning = true
            recordCount = 0
            listeningStartMs = SystemClock.elapsedRealtime()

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
        try { prefs.unregisterOnSharedPreferenceChangeListener(this) } catch (_: Throwable) {}
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null
        try { worker?.join(1000) } catch (_: Throwable) {}
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
        super.onDestroy()
    }

    private fun recordLoop() {
        val sampleRate = 16000
        val frame = 1024
        val frameMs = frame * 1000L / sampleRate

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, frame * 16)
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

        val shortBuf = ShortArray(frame)
        val preRoll = ArrayDeque<ByteArray>()
        val maxPreRoll = (3000L / frameMs).toInt()
        val startTime = SystemClock.elapsedRealtime()

        var out: FileOutputStream? = null
        var tmpFile: File? = null
        var clipStart = 0L
        var lastLoud = 0L
        var clipBytes = 0L
        var peakRms = 0
        var loudCount = 0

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
                val durationMs = clipBytes * 1000L / (sampleRate * 2L)
                val threshold = MainActivity.sensitivityToThreshold(sens)
                val keep = if (doFilter) {
                    peakRms >= threshold && durationMs >= minClipMs
                } else {
                    durationMs >= 300L
                }

                if (keep) {
                    try {
                        patchHeader(f, sampleRate, clipBytes.toInt())
                        if (saveWav(f)) {
                            recordCount++
                            updateNotif("监听中 | 已保存 $recordCount 段")
                        }
                    } catch (_: Throwable) {}
                }
                f.delete()
            }
            clipBytes = 0
            peakRms = 0
            loudCount = 0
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

                val threshold = MainActivity.sensitivityToThreshold(sens)
                val above = rms >= threshold
                if (above) {
                    loudCount++
                    lastLoud = now
                } else {
                    loudCount = 0
                }

                if (now < startTime + holdoffMin * 60_000L) {
                    preRoll.addLast(bytes)
                    while (preRoll.size > maxPreRoll) preRoll.removeFirst()
                    continue
                }

                val needLoud = if (doFilter) 2 else 1

                if (out == null) {
                    if (above && loudCount >= needLoud) {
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

                    if (now - lastLoud >= silenceSec * 1000L || now - clipStart >= maxClipSec * 1000L) {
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
            recorder.release()
            audioRecord = null
        }
    }

    private fun patchHeader(file: File, sampleRate: Int, dataLen: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(buildWavHeader(sampleRate, dataLen.toLong()))
        }
    }

    private fun saveWav(tmp: File): Boolean {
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
                true
            } else {
                fallbackSave(tmp, name)
            }
        } catch (_: Throwable) {
            fallbackSave(tmp, name)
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

    private fun updateNotif(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotif(text))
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
}
