package com.keilz.testdrive.capture

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.*
import androidx.core.app.NotificationCompat
import com.keilz.testdrive.R
import com.keilz.testdrive.data.ImuSample
import com.keilz.testdrive.data.GpsFix
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 采集层前台 Service（M2）。
 * 高保真采集：IMU 200Hz（SensorManager 快速采样）、麦克风 48kHz/16bit/mono、GPS 1Hz。
 * 统一 elapsedRealtimeNanos 时间戳，原始数据落盘（IMU 二进制 + PCM + GPS）。
 * 前台 Service + PARTIAL_WAKE_LOCK 保活。
 */
class CaptureService : Service(), SensorEventListener {

    companion object {
        const val CHANNEL_ID = "capture_channel"
        const val ACTION_START = "com.keilz.testdrive.START"
        const val ACTION_STOP = "com.keilz.testdrive.STOP"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_IMU_FILE = "imu_file"
        const val EXTRA_PCM_FILE = "pcm_file"
        const val EXTRA_GPS_FILE = "gps_file"
        const val EXTRA_TRACK_FILE = "track_file"
        const val NOTIFICATION_ID = 1001

        // 采样率（高保真档）
        const val IMU_RATE_HZ = 200
        const val AUDIO_SAMPLE_RATE = 48000
        const val GPS_MIN_INTERVAL_MS = 1000L
    }

    private lateinit var sensorManager: SensorManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioThread: Thread? = null
    private val recording = AtomicBoolean(false)

    private var imuOut: DataOutputStream? = null
    private var pcmOut: FileOutputStream? = null
    private var gpsOut: FileOutputStream? = null
    private var trackOut: FileOutputStream? = null

    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null

    private val reckoner = DeadReckoner()
    private var lastTrackWriteNs = 0L

    private var sessionId: Long = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                sessionId = intent.getLongExtra(EXTRA_SESSION_ID, 0)
                val imuFile = intent.getStringExtra(EXTRA_IMU_FILE) ?: ""
                val pcmFile = intent.getStringExtra(EXTRA_PCM_FILE) ?: ""
                val gpsFile = intent.getStringExtra(EXTRA_GPS_FILE) ?: ""
                val trackFile = intent.getStringExtra(EXTRA_TRACK_FILE) ?: ""
                startCapture(imuFile, pcmFile, gpsFile, trackFile)
            }
            ACTION_STOP -> stopCapture()
        }
        return START_STICKY
    }

    private fun startCapture(imuFile: String, pcmFile: String, gpsFile: String, trackFile: String) {
        if (recording.get()) return
        recording.set(true)
        CaptureState.setRecording(true)

        // 前台 Service（麦克风 + 定位类型）
        startForeground(NOTIFICATION_ID, buildNotification("采集中..."),
            if (Build.VERSION.SDK_INT >= 30)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            else 0)

        // WakeLock 保活
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "testdrive:capture").apply {
            acquire(6 * 60 * 60 * 1000L) // 最长 6 小时
        }

        // 打开输出文件
        imuOut = DataOutputStream(FileOutputStream(File(imuFile), false))
        pcmOut = FileOutputStream(File(pcmFile), false)
        gpsOut = FileOutputStream(File(gpsFile), true)
        if (trackFile.isNotEmpty()) {
            trackOut = FileOutputStream(File(trackFile), false)
            reckoner.reset()
            lastTrackWriteNs = 0L
        }

        // 注册传感器
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        sensorManager.registerListener(this, accel, 1000000 / IMU_RATE_HZ)
        sensorManager.registerListener(this, gyro, 1000000 / IMU_RATE_HZ)

        // 启动麦克风采集线程
        audioThread = Thread { recordAudio() }.also { it.start() }

        // 启动 GPS
        startGps()
    }

    /** 麦克风采集（独立线程，48kHz 16bit mono） */
    private fun recordAudio() {
        val minBuf = AudioRecord.getMinBufferSize(
            AUDIO_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf * 2, 4096)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                AUDIO_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufSize)
        } catch (e: Exception) { null }

        if (record == null) return
        record.startRecording()
        val buf = ShortArray(bufSize / 2)
        while (recording.get()) {
            val n = record.read(buf, 0, buf.size)
            if (n > 0) {
                // 16bit PCM little-endian 写盘
                val bytes = ByteArray(n * 2)
                for (i in 0 until n) {
                    bytes[i * 2] = (buf[i].toInt() and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((buf[i].toInt() shr 8) and 0xFF).toByte()
                }
                // 实时噪声电平：短时 RMS 转相对 dB，推给录制界面
                var sumSq = 0.0
                for (i in 0 until n) {
                    val s = buf[i].toDouble()
                    sumSq += s * s
                }
                val rms = kotlin.math.sqrt(sumSq / n)
                // 相对满量程 32768 的 dBFS：静音趋近 -90，最响 0。下限钳 -90 避免静音时 -Inf。
                val db = if (rms < 1.0) -90f
                    else (20.0 * kotlin.math.log10(rms / 32768.0)).toFloat().coerceIn(-90f, 0f)
                CaptureState.setNoiseLevelDb(db)
                // 停止时主线程会 close 流，此处必须捕获竞态异常，否则崩溃
                try {
                    pcmOut?.write(bytes)
                } catch (_: Exception) {
                    break
                }
            }
        }
        record.stop()
        record.release()
    }

    /** GPS 采集 */
    private fun startGps() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        locationManager = lm
        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                val fix = GpsFix(
                    tNs = SystemClock.elapsedRealtimeNanos(),
                    lat = loc.latitude,
                    lon = loc.longitude,
                    vKmh = loc.speed * 3.6f,
                    headingDeg = loc.bearing
                )
                CaptureState.setSpeed(fix.vKmh)
                val line = "${fix.tNs},${fix.lat},${fix.lon},${fix.vKmh},${fix.headingDeg}\n"
                try {
                    gpsOut?.write(line.toByteArray())
                } catch (_: Exception) {}
            }
        }
        locationListener = listener
        try {
            lm.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, GPS_MIN_INTERVAL_MS, 0f, listener)
        } catch (e: SecurityException) {
            // 权限不足，忽略（UI 层已申请）
        }
    }

    /** 传感器回调：IMU 数据写入二进制文件 */
    override fun onSensorChanged(event: SensorEvent) {
        val tNs = SystemClock.elapsedRealtimeNanos()
        try {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    imuOut?.apply {
                        // 格式：type(1B) + tNs(8B) + 3 float
                        writeByte(0) // 0 = 加速度
                        writeLong(tNs)
                        writeFloat(event.values[0])
                        writeFloat(event.values[1])
                        writeFloat(event.values[2])
                    }
                    // 实时垂向加速度（去重力，推 UI 曲线）
                    val az = event.values[2].toDouble() // 手机坐标 Z：平放朝上时约 +9.8
                    val azFiltered = highPassGravity(az)
                    CaptureState.setVertAccel(azFiltered.toFloat())
                    // 航位推算：喂加速度，只记时间戳（角速度在陀螺仪回调里一起算）
                    updateReckoning(tNs, ax = event.values[0].toDouble(),
                        ay = event.values[1].toDouble(), az = az,
                        gx = 0.0, gy = 0.0, gz = 0.0)
                }
                Sensor.TYPE_GYROSCOPE -> {
                    imuOut?.apply {
                        writeByte(1) // 1 = 陀螺仪
                        writeLong(tNs)
                        writeFloat(event.values[0])
                        writeFloat(event.values[1])
                        writeFloat(event.values[2])
                    }
                    lastGyroX = event.values[0].toDouble()
                    lastGyroY = event.values[1].toDouble()
                    lastGyroZ = event.values[2].toDouble()
                }
            }
        } catch (_: Exception) {
            // 停止时流可能已 close，忽略
        }
    }

    // 加速度/陀螺仪分属不同回调，这里分开累积：陀螺仪先到就记 gyro，加速度先到就记 accel。
    // 简化：加速度回调里用上次的 gyro 值推进（200Hz 下两回调时间差极小）。
    private var lastGyroX = 0.0; private var lastGyroY = 0.0; private var lastGyroZ = 0.0

    private fun updateReckoning(tNs: Long, ax: Double, ay: Double, az: Double,
                                gx: Double, gy: Double, gz: Double) {
        if (gx != 0.0 || gy != 0.0 || gz != 0.0) {
            lastGyroX = gx; lastGyroY = gy; lastGyroZ = gz
        }
        if (trackOut == null) return
        val (x, y) = reckoner.update(tNs, ax, ay, az, lastGyroX, lastGyroY, lastGyroZ)
        // 每 100ms 写一次（10Hz 轨迹点，够画缩略图）
        if (tNs - lastTrackWriteNs >= 100_000_000L) {
            lastTrackWriteNs = tNs
            try {
                trackOut?.write("%.2f,%.2f\n".format(x, y).toByteArray())
            } catch (_: Exception) {}
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // 一阶高通滤波去除重力直流分量（重力≈0Hz，截止约 0.5Hz）
    private var gravityFilterPrev = 0.0
    private var gravityFilterOut = 0.0
    private fun highPassGravity(input: Double): Double {
        // y[n] = α·(y[n-1] + x[n] - x[n-1])，α = RC/(RC+dt)，dt=1/200s，RC=0.4s
        val alpha = 0.4 / (0.4 + 0.005)
        gravityFilterOut = alpha * (gravityFilterOut + input - gravityFilterPrev)
        gravityFilterPrev = input
        return gravityFilterOut
    }

    private fun stopCapture() {
        if (!recording.getAndSet(false)) return

        CaptureState.setRecording(false)
        CaptureState.setSpeed(0f)
        sensorManager.unregisterListener(this)
        // 先移除 GPS 回调，避免 close 后仍写入
        locationListener?.let { try { locationManager?.removeUpdates(it) } catch (_: Exception) {} }
        audioThread?.interrupt()
        try { imuOut?.close() } catch (_: Exception) {}
        try { pcmOut?.close() } catch (_: Exception) {}
        try { gpsOut?.close() } catch (_: Exception) {}
        try { trackOut?.close() } catch (_: Exception) {}
        wakeLock?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID, "试驾采集", NotificationManager.IMPORTANCE_LOW)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("试驾对比")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notify)
            .setOngoing(true)
            .build()
    }
}
