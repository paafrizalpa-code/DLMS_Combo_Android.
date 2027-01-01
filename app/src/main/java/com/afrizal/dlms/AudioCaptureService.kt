package com.afrizal.dlms

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Base64
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class AudioCaptureService : Service() {

    companion object {
        const val ACTION_START = "com.afrizal.dlms.action.START_CAPTURE"
        const val ACTION_STOP = "com.afrizal.dlms.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        const val EXTRA_CAPTURE_ALL = "capture_all"
        const val SAMPLE_RATE = 48000
        private const val CHANNEL_ID = "dlms_audio_bridge"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var onPcmFrame: ((base64: String, sampleRate: Int, rms: Float) -> Unit)? = null

        @Volatile
        var onStateChanged: ((active: Boolean, message: String) -> Unit)? = null
    }

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture("Audio bridge dihentikan")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    notifyState(false, "Capture audio internal butuh Android 10+")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }
                val captureAll = intent.getBooleanExtra(EXTRA_CAPTURE_ALL, true)
                if (resultCode != 0 && data != null) {
                    startCaptureQ(resultCode, data, captureAll)
                } else {
                    notifyState(false, "Izin capture audio ditolak")
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DLMS YouTube Audio Bridge",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("DLMS Combo Audio Bridge")
            .setContentText("Nyambungke suara YouTube menyang IN A–D DLMS")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun startCaptureQ(resultCode: Int, data: Intent, captureAll: Boolean) {
        stopCaptureInternal()
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val projection = mpm.getMediaProjection(resultCode, data)
            if (projection == null) {
                notifyState(false, "MediaProjection gagal dibuat")
                stopSelf()
                return
            }
            mediaProjection = projection
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture("Capture audio berhenti")
                    stopSelf()
                }
            }, mainHandler)

            val configBuilder = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            if (!captureAll) {
                configBuilder.addMatchingUid(Process.myUid())
            }
            val config = configBuilder.build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                notifyState(false, "AudioRecord gagal diinisialisasi")
                stopSelf()
                return
            }

            audioRecord = record
            record.startRecording()
            running.set(true)
            isRunning = true
            notifyState(true, "Suara YouTube nyambung menyang IN A–D DLMS!")

            captureThread = Thread {
                val samplesPerFrame = 2048
                val shortBuf = ShortArray(samplesPerFrame)
                val byteBuf = ByteBuffer.allocate(samplesPerFrame * 2).order(ByteOrder.LITTLE_ENDIAN)
                while (running.get()) {
                    val read = record.read(shortBuf, 0, samplesPerFrame)
                    if (read > 0) {
                        val cb = onPcmFrame ?: continue
                        byteBuf.clear()
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val s = shortBuf[i]
                            byteBuf.putShort(s)
                            val n = s / 32768.0
                            sumSq += n * n
                        }
                        val rms = (sqrt(sumSq / read) * 2.6).toFloat().coerceIn(0f, 1f)
                        val encoded = Base64.encodeToString(byteBuf.array(), 0, read * 2, Base64.NO_WRAP)
                        cb(encoded, SAMPLE_RATE, rms)
                    } else if (read < 0) {
                        break
                    }
                }
            }.apply {
                name = "DLMSAudioCapture"
                priority = Thread.MAX_PRIORITY
                start()
            }
        } catch (se: SecurityException) {
            notifyState(false, "Izin rekam audio durung diwenehake")
            stopSelf()
        } catch (t: Throwable) {
            notifyState(false, "Gagal bridge audio: ${t.message ?: "error"}")
            stopSelf()
        }
    }

    private fun stopCapture(reason: String) {
        stopCaptureInternal()
        notifyState(false, reason)
    }

    private fun stopCaptureInternal() {
        running.set(false)
        isRunning = false
        try {
            captureThread?.join(300)
        } catch (_: InterruptedException) {}
        captureThread = null
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {}
        try {
            audioRecord?.release()
        } catch (_: Throwable) {}
        audioRecord = null
        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {}
        mediaProjection = null
    }

    private fun notifyState(active: Boolean, message: String) {
        mainHandler.post { onStateChanged?.invoke(active, message) }
    }

    override fun onDestroy() {
        stopCaptureInternal()
        super.onDestroy()
    }
}
