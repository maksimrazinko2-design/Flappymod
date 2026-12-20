
package com.flappypilot.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.flappypilot.Diagnostics
import com.flappypilot.accessibility.GameTapService
import com.flappypilot.control.FlightController
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null

    private val worker = Executors.newSingleThreadExecutor()
    // Keep at most one frame in flight; ImageReader has only two image buffers.
    private val processingFrame = AtomicBoolean(false)

    @Volatile
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        try {
            if (projection != null) {
                Log.w(TAG, "Capture is already running")
                return START_NOT_STICKY
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }

            val code = intent?.getIntExtra(
                EXTRA_CODE,
                Activity.RESULT_CANCELED
            ) ?: Activity.RESULT_CANCELED

            @Suppress("DEPRECATION")
            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                intent?.getParcelableExtra(EXTRA_DATA)
            }

            if (code != Activity.RESULT_OK || data == null) {
                FlightController.autopilotEnabled = false
                FlightController.lastStatus = "Разрешение захвата не получено"
                stopSelf()
                return START_NOT_STICKY
            }

            val manager = getSystemService(
                Context.MEDIA_PROJECTION_SERVICE
            ) as MediaProjectionManager

            projection = manager.getMediaProjection(code, data)
            Diagnostics.event("CAPTURE", "MediaProjection created")

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped")
                    Diagnostics.event("CAPTURE", "Projection stopped by Android")
                    FlightController.autopilotEnabled = false
                    FlightController.lastStatus = "Захват остановлен"
                    stopSelf()
                }
            }

            projection?.registerCallback(callback, null)

            val metrics = android.util.DisplayMetrics()

            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(metrics)

            reader = ImageReader.newInstance(
                metrics.widthPixels,
                metrics.heightPixels,
                PixelFormat.RGBA_8888,
                2
            )

            reader?.setOnImageAvailableListener({ source ->
                val image = try {
                    source.acquireLatestImage()
                } catch (e: Exception) {
                    Log.e(TAG, "Could not acquire image", e)
                    null
                } ?: return@setOnImageAvailableListener

                // Drop intermediate frames while analysis is busy. Holding acquired
                // Image objects in the executor queue exhausts ImageReader's buffers.
                if (!processingFrame.compareAndSet(false, true)) {
                    image.close()
                    return@setOnImageAvailableListener
                }

                try {
                    worker.execute {
                        try {
                            if (stopping) return@execute

                            val plane = image.planes[0]
                            val buffer = plane.buffer
                            val pixelStride = plane.pixelStride
                            val rowStride = plane.rowStride
                            val rowPadding =
                                rowStride - pixelStride * image.width

                            val bitmap = Bitmap.createBitmap(
                                image.width + rowPadding / pixelStride,
                                image.height,
                                Bitmap.Config.ARGB_8888
                            )

                            bitmap.copyPixelsFromBuffer(buffer)

                            val frame = Bitmap.createBitmap(
                                bitmap,
                                0,
                                0,
                                image.width,
                                image.height
                            )

                            // createBitmap may return the source when the crop covers the full bitmap.
                            // Recycle only when the cropped frame is a distinct bitmap.
                            if (frame !== bitmap) {
                                bitmap.recycle()
                            }

                            val tap = try {
                                FlightController.onFrame(frame)
                            } finally {
                                frame.recycle()
                            }

                            val service = GameTapService.instance

                            if (service != null && GameTapService.overlayReady) {
                                service.updateOverlay(
                                    FlightController.latestDetection,
                                    FlightController.confidence,
                                    FlightController.lastStatus
                                )
                            } else {
                                Log.w(
                                    TAG,
                                    "Accessibility overlay is not connected"
                                )
                            }

                            if (tap) {
                                Diagnostics.event("CONTROL", "Jump request delivered; accessibilityReady=" + GameTapService.overlayReady)
                                if (service != null) {
                                    service.tap()
                                } else {
                                    FlightController.lastStatus =
                                        "Служба касаний временно недоступна · ожидание"
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Frame processing failed", e)
                            Diagnostics.event("ERROR", "Frame processing failed: " + e.javaClass.simpleName + ": " + e.message)
                            // A single bad frame must not disarm the user's
                            // autopilot. The next frame is still processed normally.
                            FlightController.lastStatus =
                                "Сбой кадра · повторная обработка: ${e.javaClass.simpleName}"

                            GameTapService.instance?.updateOverlay(
                                null,
                                0f,
                                FlightController.lastStatus
                            )
                        } finally {
                            image.close()
                            processingFrame.set(false)
                        }
                    }
                } catch (e: Exception) {
                    image.close()
                    processingFrame.set(false)
                    Log.e(TAG, "Could not queue frame", e)
                }
            }, null)

            display = projection?.createVirtualDisplay(
                "FlappyPilotCapture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface,
                null,
                null
            )

            if (display == null) {
                throw IllegalStateException("VirtualDisplay is null")
            }

            Log.i(
                TAG,
                "Capture started: ${metrics.widthPixels}x${metrics.heightPixels}"
            )

            if (GameTapService.overlayReady) {
                GameTapService.instance?.updateOverlay(
                    null,
                    0f,
                    "ЗАХВАТ ЗАПУЩЕН"
                )
            } else {
                FlightController.lastStatus =
                    "Захват запущен, но оверлей не подключён"
            }

        } catch (e: Exception) {
            Log.e(TAG, "Capture startup failed", e)
            Diagnostics.event("ERROR", "Capture startup failed: " + e.javaClass.simpleName + ": " + e.message)

            FlightController.autopilotEnabled = false
            FlightController.lastStatus =
                "Ошибка запуска захвата: ${e.javaClass.simpleName}"

            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val channelId = "flappypilot_capture"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "FlappyPilot screen capture",
                NotificationManager.IMPORTANCE_LOW
            )

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("FlappyPilot")
            .setContentText("Захват экрана активен")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopping = true
        FlightController.autopilotEnabled = false

        try {
            display?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Display release failed", e)
        }

        try {
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        } catch (e: Exception) {
            Log.e(TAG, "ImageReader cleanup failed", e)
        }

        try {
            projection?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Projection cleanup failed", e)
        }

        display = null
        reader = null
        projection = null

        worker.shutdownNow()

        super.onDestroy()
    }

    companion object {
        private const val TAG = "FlappyPilotCapture"
        private const val NOTIFICATION_ID = 41

        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
    }
}
