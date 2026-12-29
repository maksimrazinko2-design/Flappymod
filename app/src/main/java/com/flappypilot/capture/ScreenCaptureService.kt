package com.flappypilot.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.flappypilot.Diagnostics
import com.flappypilot.accessibility.GameTapService
import com.flappypilot.control.FlightController
import com.flappypilot.control.PixelDetector
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val worker = Executors.newSingleThreadExecutor()
    // Reused by the single worker; FlightController consumes the array synchronously.
    private var pixelBuffer = IntArray(0)
    private val processing = AtomicBoolean(false)
    private val latestPendingImage = AtomicReference<Image?>(null)
    @Volatile private var stopping = false
    @Volatile private var timestampModeLogged = false
    @Volatile private var timestampFallbackLogged = false
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var lastFrameArrivalMs = 0L
    private var startWidthPx = 0
    private var startHeightPx = 0
    private var displayManager: DisplayManager? = null
    // Fires on rotation or resize. Projection geometry would no longer match the detector's fractions.
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (stopping || !isRunning) return
            val (w, h) = currentDisplaySize()
            if (w != startWidthPx || h != startHeightPx) {
                Diagnostics.event("CAPTURE", "Display size changed ${startWidthPx}x$startHeightPx -> ${w}x$h; capture stopped")
                FlightController.stopAutopilot("Экран повёрнут или изменил размер · захват остановлен, запустите заново")
                stopSelf()
            }
        }
    }
    // Watchdog: a static screen or a stalled pipeline produces no frames, and without this no miss would ever be counted.
    private val watchdog = object : Runnable {
        override fun run() {
            if (stopping || !isRunning) return
            val silenceMs = SystemClock.elapsedRealtime() - lastFrameArrivalMs
            if (FlightController.autopilotEnabled && silenceMs > WATCHDOG_STALL_MS) {
                Diagnostics.event("CAPTURE", "No frames for ${silenceMs}ms")
                FlightController.onDroppedFrame("Нет новых кадров от захвата", Diagnostics.medianFrameToGestureMs() ?: FlightController.cooldownMs)
            }
            mainHandler.postDelayed(this, WATCHDOG_PERIOD_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null) return START_NOT_STICKY
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(NOTIFICATION_ID, notification())
            val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
            @Suppress("DEPRECATION")
            val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent?.getParcelableExtra(EXTRA_DATA)
            if (code != Activity.RESULT_OK || data == null) {
                FlightController.stopAutopilot("Разрешение захвата не получено")
                stopSelf(); return START_NOT_STICKY
            }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    FlightController.stopAutopilot("Захват остановлен Android")
                    Diagnostics.event("CAPTURE", "Projection stopped by Android")
                    stopSelf()
                }
            }
            projection?.registerCallback(callback, null)
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

            // Half-resolution capture preserves aspect ratio and reduces pixel traffic ~4x.
            // Risk: small hats may be missed; verify detector recall on the target game skin.
            startWidthPx = metrics.widthPixels
            startHeightPx = metrics.heightPixels
            val captureWidth = max(240, metrics.widthPixels / CAPTURE_SCALE)
            val captureHeight = max(400, metrics.heightPixels / CAPTURE_SCALE)
            reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
            reader?.setOnImageAvailableListener({ source ->
                lastFrameArrivalMs = SystemClock.elapsedRealtime()
                val image = try { source.acquireLatestImage() } catch (e: Exception) {
                    Log.e(TAG, "Could not acquire image", e); null
                } ?: return@setOnImageAvailableListener
                if (stopping) { image.close(); return@setOnImageAvailableListener }
                // Keep only the newest waiting image while one frame is being processed.
                latestPendingImage.getAndSet(image)?.close()
                scheduleDrain()
            }, null)
            display = projection?.createVirtualDisplay(
                "FlappyPilotCapture", captureWidth, captureHeight, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null
            ) ?: throw IllegalStateException("VirtualDisplay is null")
            FlightController.overlayScale = metrics.widthPixels.toFloat() / captureWidth
            isRunning = true
            displayManager = getSystemService(DisplayManager::class.java)
            displayManager?.registerDisplayListener(displayListener, mainHandler)
            lastFrameArrivalMs = SystemClock.elapsedRealtime()
            mainHandler.postDelayed(watchdog, WATCHDOG_PERIOD_MS)
            FlightController.lastStatus = "Захват запущен · ${captureWidth}x$captureHeight"
            Diagnostics.event("CAPTURE", "Started source=${metrics.widthPixels}x${metrics.heightPixels} capture=${captureWidth}x$captureHeight scale=$CAPTURE_SCALE")
        } catch (e: Exception) {
            FlightController.stopAutopilot("Ошибка конвейера захвата: ${e.javaClass.simpleName}")
            Diagnostics.event("ERROR", "Capture startup failed: ${e.javaClass.simpleName}: ${e.message}")
            Log.e(TAG, "Capture startup failed", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun currentDisplaySize(): Pair<Int, Int> {
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun scheduleDrain() {
        if (!processing.compareAndSet(false, true)) return
        try {
            worker.execute {
                try {
                    while (!stopping) {
                        val image = latestPendingImage.getAndSet(null) ?: break
                        processImage(image)
                    }
                } finally {
                    processing.set(false)
                    if (!stopping && latestPendingImage.get() != null) scheduleDrain()
                }
            }
        } catch (e: Exception) {
            processing.set(false)
            latestPendingImage.getAndSet(null)?.close()
            FlightController.stopAutopilot("Ошибка очереди кадров")
            Diagnostics.event("ERROR", "Could not queue frame: ${e.javaClass.simpleName}")
        }
    }

    private fun processImage(image: Image) {
        try {
            if (stopping) return
            val arrivalElapsedNanos = SystemClock.elapsedRealtimeNanos()
            // System.nanoTime() and Image.timestamp use CLOCK_MONOTONIC on standard
            // Android implementations. Calibrate their offset against elapsedRealtime
            // for every callback so time spent asleep since boot does not skew age.
            val mapped = FrameTimestampMapper.map(
                image.timestamp, arrivalElapsedNanos, System.nanoTime(), MAX_TIMESTAMP_AGE_MS
            )
            val timestamp = mapped.elapsedRealtimeNanos
            val ageMs = mapped.ageMs
            Diagnostics.recordFrameAge(ageMs)
            if (mapped.usedImageTimestamp) {
                if (!timestampModeLogged) {
                    timestampModeLogged = true
                    Diagnostics.event("CLOCK", "Image timestamp calibrated; elapsed/monotonic offset=${mapped.clockOffsetNanos / 1_000_000L}ms")
                }
            } else if (!timestampFallbackLogged) {
                timestampFallbackLogged = true
                Diagnostics.event("CLOCK", "Image timestamp rejected; using ImageReader arrival time; offset=${mapped.clockOffsetNanos / 1_000_000L}ms")
            }
            if (ageMs > MAX_FRAME_AGE_MS) {
                Diagnostics.event("FRAME_DROP", "stale ageMs=$ageMs")
                FlightController.onDroppedFrame("Устаревший кадр · пропуск", Diagnostics.medianFrameToGestureMs() ?: FlightController.cooldownMs)
                return
            }
            val plane = image.planes[0]
            val buffer = plane.buffer.duplicate().order(ByteOrder.nativeOrder())
            val base = buffer.position()
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val width = image.width
            val height = image.height
            if (pixelBuffer.size != width * height) pixelBuffer = IntArray(width * height)
            val pixels = pixelBuffer
            val sampleStep = PixelDetector.samplingStep(width)
            // PixelDetector reads only these grid coordinates, so avoid converting
            // the other ~75% of RGBA pixels on the common 540px capture width.
            for (y in 0 until height step sampleStep) {
                if (stopping) return
                val row = base + y * rowStride
                val out = y * width
                for (x in 0 until width step sampleStep) {
                    val offset = row + x * pixelStride
                    val r = buffer.get(offset).toInt() and 0xff
                    val g = buffer.get(offset + 1).toInt() and 0xff
                    val b = buffer.get(offset + 2).toInt() and 0xff
                    pixels[out + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            if (stopping) return
            val latencyMs = Diagnostics.medianFrameToGestureMs() ?: FlightController.cooldownMs
            val tap = FlightController.onPixels(pixels, width, height, timestamp / 1_000_000L, latencyMs)
            val service = GameTapService.instance
            if (FlightController.debugOverlayEnabled && !FlightController.autopilotEnabled && service != null) {
                service.updateOverlay(FlightController.latestDetection, FlightController.confidence, FlightController.lastStatus)
            }
            if (tap) {
                if (service != null && GameTapService.overlayReady) service.tap(timestamp)
                else FlightController.stopAutopilot("Служба касаний недоступна · автопилот выключен")
            }
        } catch (e: Exception) {
            FlightController.stopAutopilot("Ошибка обработки кадра: ${e.javaClass.simpleName}")
            Diagnostics.event("ERROR", "Frame processing failed: ${e.javaClass.simpleName}: ${e.message}")
            Log.e(TAG, "Frame processing failed", e)
        } finally {
            image.close()
        }
    }

    private fun notification(): Notification {
        val channelId = "flappypilot_capture"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "FlappyPilot screen capture", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, channelId).setContentTitle("FlappyPilot")
            .setContentText("Захват экрана активен").setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true).build()
    }

    override fun onDestroy() {
        stopping = true
        isRunning = false
        mainHandler.removeCallbacks(watchdog)
        try { displayManager?.unregisterDisplayListener(displayListener) } catch (e: Exception) { Log.w(TAG, "Display listener cleanup", e) }
        FlightController.stopAutopilot("Захват остановлен")
        latestPendingImage.getAndSet(null)?.close()
        try { reader?.setOnImageAvailableListener(null, null); reader?.close() } catch (e: Exception) { Log.w(TAG, "Reader cleanup", e) }
        try { display?.release() } catch (e: Exception) { Log.w(TAG, "Display cleanup", e) }
        try { projection?.stop() } catch (e: Exception) { Log.w(TAG, "Projection cleanup", e) }
        reader = null; display = null; projection = null; pixelBuffer = IntArray(0)
        worker.shutdownNow()
        Diagnostics.event("CAPTURE", "Service destroyed; worker stopped")
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FlappyPilotCapture"
        private const val NOTIFICATION_ID = 41
        private const val CAPTURE_SCALE = 2 // 1/2 width and height -> approximately 1/4 pixels.
        private const val MAX_FRAME_AGE_MS = 120L
        private const val MAX_TIMESTAMP_AGE_MS = 1_000L
        private const val WATCHDOG_PERIOD_MS = 250L
        private const val WATCHDOG_STALL_MS = 400L
        @Volatile var isRunning: Boolean = false
            private set
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
    }
}
